package com.media.bus.iam.sales.service

import com.media.bus.common.exceptions.BusinessException
import com.media.bus.iam.auth.result.AuthResult
import com.media.bus.iam.port.StopAdminPort
import com.media.bus.iam.port.dto.stop.RegionInfo
import com.media.bus.iam.sales.dto.*
import com.media.bus.iam.sales.entity.CommissionPremiumDistrictVersionEntity
import com.media.bus.iam.sales.entity.CommissionRateTableEntity
import com.media.bus.iam.sales.entity.SalesAgencyRateEntity
import com.media.bus.iam.sales.entity.enums.SellerType
import com.media.bus.iam.sales.repository.CommissionPremiumDistrictRepository
import com.media.bus.iam.sales.repository.CommissionRateTableRepository
import com.media.bus.iam.sales.repository.SalesAgencyRateRepository
import com.media.bus.iam.sales.repository.SalesAgencyRepository
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.LocalDate
import java.util.*

/** 수수료 요율표·할증 자치구·대행사 요율 판 관리 서비스. 판은 쌓기만 하고 고치지 않는다 */
@Service
class CommissionRateService(
    private val rateTableRepository: CommissionRateTableRepository,
    private val premiumDistrictRepository: CommissionPremiumDistrictRepository,
    private val agencyRepository: SalesAgencyRepository,
    private val agencyRateRepository: SalesAgencyRateRepository,
    private val salesCalendar: SalesCalendar,
    private val stopAdminPort: StopAdminPort,
) {

    private val log = LoggerFactory.getLogger(javaClass)

    /** 요율표 판을 최신 적용 순으로 돌려준다 */
    @Transactional(readOnly = true)
    fun findRateTables(sellerType: SellerType?): List<CommissionRateTableResponse> =
        rateTableRepository.findAll(sellerType).map(CommissionRateTableResponse::from)

    /** 기준일에 적용되는 유형별 요율표와 할증 자치구 목록을 돌려준다 */
    @Transactional(readOnly = true)
    fun findEffective(date: LocalDate): EffectiveCommissionPolicyResponse {
        val premium = premiumDistrictRepository.findEffectiveVersion(date)

        return EffectiveCommissionPolicyResponse(
            date = date,
            incentive = rateTableRepository.findEffective(SellerType.INCENTIVE, date)?.let(CommissionRateTableResponse::from),
            salaried = rateTableRepository.findEffective(SellerType.SALARIED, date)?.let(CommissionRateTableResponse::from),
            premiumDistricts = premium?.let { premiumVersionResponse(it) },
        )
    }

    /** 유형별 필수 칸과 시작일을 검사하고, 유형의 등록을 잠근 뒤 요율표 판을 쌓는다. 시작일에 그때까지 적용되던 판을 함께 돌려준다 */
    @Transactional
    fun createRateTable(request: CreateCommissionRateTableRequest, adminId: UUID): Change<CommissionRateTableResponse> {
        salesCalendar.requireOpen(request.effectiveFrom)
        requireTierFields(request.sellerType, request)

        return appendRateTable(request.sellerType, request.effectiveFrom, request, request.reason, adminId)
    }

    /** 같은 시작일의 인센티브형·급여형 요율표와 할증 자치구 판을 한 트랜잭션에 쌓는다. 모두 검사한 뒤 인센티브형, 급여형, 할증 자치구 순서로 잠근다 */
    @Transactional
    fun createPolicyVersions(request: CreateCommissionPolicyVersionsRequest, adminId: UUID): CommissionPolicyVersionsChange {
        if (request.incentive == null && request.salaried == null && request.premiumDistricts == null) {
            throw BusinessException(AuthResult.COMMISSION_POLICY_VERSIONS_EMPTY)
        }

        salesCalendar.requireOpen(request.effectiveFrom)
        request.incentive?.let { requireTierFields(SellerType.INCENTIVE, it) }
        request.salaried?.let { requireTierFields(SellerType.SALARIED, it) }
        val districts = request.premiumDistricts?.let(::normalizeDistricts)

        val incentive = request.incentive?.let { appendRateTable(SellerType.INCENTIVE, request.effectiveFrom, it, request.reason, adminId) }
        val salaried = request.salaried?.let { appendRateTable(SellerType.SALARIED, request.effectiveFrom, it, request.reason, adminId) }
        val premiumDistricts = districts?.let { appendPremiumDistrictVersion(request.effectiveFrom, it, request.reason, adminId) }

        return CommissionPolicyVersionsChange(request.effectiveFrom, incentive, salaried, premiumDistricts)
    }

    /** 할증 자치구 목록 판을 최신 적용 순으로 돌려준다 */
    @Transactional(readOnly = true)
    fun findPremiumDistrictVersions(): List<PremiumDistrictVersionResponse> {
        val versions = premiumDistrictRepository.findAllVersions()
        val districts = premiumDistrictRepository.findDistricts(versions.map { it.id.value })

        return versions.map { PremiumDistrictVersionResponse.from(it, districts[it.id.value].orEmpty()) }
    }

    /** 판 등록을 잠근 뒤 할증 자치구 목록 판을 쌓는다. 시작일에 그때까지 적용되던 판을 함께 돌려준다 */
    @Transactional
    fun createPremiumDistrictVersion(request: CreatePremiumDistrictVersionRequest, adminId: UUID): Change<PremiumDistrictVersionResponse> {
        salesCalendar.requireOpen(request.effectiveFrom)
        val districts = normalizeDistricts(request.districts)

        return appendPremiumDistrictVersion(request.effectiveFrom, districts, request.reason, adminId)
    }

    /** 대행사 요율 판을 최신 적용 순으로 돌려준다 */
    @Transactional(readOnly = true)
    fun findAgencyRates(agencyId: UUID): List<SalesAgencyRateResponse> {
        agencyRepository.findById(agencyId) ?: throw BusinessException(AuthResult.SALES_AGENCY_NOT_FOUND)

        return agencyRateRepository.findAllByAgencyId(agencyId).map(SalesAgencyRateResponse::from)
    }

    /** 대행사 행을 잠그고 요율 판을 쌓는다. 시작일에 그때까지 적용되던 판을 함께 돌려준다 */
    @Transactional
    fun createAgencyRate(
        agencyId: UUID,
        request: CreateSalesAgencyRateRequest,
        adminId: UUID,
    ): Change<SalesAgencyRateResponse> {
        salesCalendar.requireOpen(request.effectiveFrom)
        val agency = agencyRepository.findByIdForUpdate(agencyId) ?: throw BusinessException(AuthResult.SALES_AGENCY_NOT_FOUND)
        val before = agencyRateRepository.findEffective(listOf(agencyId), request.effectiveFrom)[agencyId]
            ?.let(SalesAgencyRateResponse::from)
        val created = SalesAgencyRateEntity.create(
            agency = agency,
            rate = request.rate,
            effectiveFrom = request.effectiveFrom,
            revision = agencyRateRepository.nextRevision(agencyId, request.effectiveFrom),
            reason = request.reason,
            createdBy = adminId,
        )

        return Change(before = before, after = SalesAgencyRateResponse.from(created))
    }

    private fun requireTierFields(sellerType: SellerType, fields: CommissionRateTableFields) {
        val tierFields = listOf(fields.lowTierCount, fields.lowTierRate, fields.premiumCountsTowardTier)

        when (sellerType) {
            SellerType.SALARIED -> if (tierFields.any { it == null }) {
                throw BusinessException(AuthResult.COMMISSION_RATE_TABLE_FIELD_REQUIRED)
            }
            SellerType.INCENTIVE -> if (tierFields.any { it != null }) {
                throw BusinessException(AuthResult.COMMISSION_RATE_TABLE_FIELD_NOT_ALLOWED)
            }
        }
    }

    private fun normalizeDistricts(items: List<PremiumDistrictItem>): List<Pair<String, String>> {
        val districts = items.map { it.sidoCode.trim() to it.sigunguCode.trim() }

        if (districts.toSet().size != districts.size) {
            throw BusinessException(AuthResult.PREMIUM_DISTRICT_DUPLICATED)
        }

        requireKnownDistricts(districts)

        return districts
    }

    /** 각 시군구가 지역 기준 데이터에 있고 사용 중이며 상위가 함께 보낸 사용 중인 시도인지 확인한다 */
    private fun requireKnownDistricts(districts: List<Pair<String, String>>) {
        if (districts.isEmpty()) return
        val regions = stopAdminPort.getRegionsByCodes(districts.flatMap { it.toList() }.toSet()).associateBy { it.code }
        val unknown = districts.filterNot { (sidoCode, sigunguCode) ->
            val sido = regions[sidoCode]
            val sigungu = regions[sigunguCode]
            sido != null && sido.active && sido.level == RegionInfo.SIDO &&
                sigungu != null && sigungu.active && sigungu.level == RegionInfo.SIGUNGU && sigungu.parentCode == sidoCode
        }

        if (unknown.isNotEmpty()) {
            log.warn("[CommissionRateService] 지역 기준 데이터와 맞지 않는 할증 자치구. districts={}", unknown)
            throw BusinessException(AuthResult.PREMIUM_DISTRICT_REGION_INVALID)
        }
    }

    private fun appendRateTable(
        sellerType: SellerType,
        effectiveFrom: LocalDate,
        fields: CommissionRateTableFields,
        reason: String?,
        adminId: UUID,
    ): Change<CommissionRateTableResponse> {
        rateTableRepository.lockSellerType(sellerType)
        val before = rateTableRepository.findEffective(sellerType, effectiveFrom)?.let(CommissionRateTableResponse::from)
        val created = CommissionRateTableEntity.create(
            sellerType = sellerType,
            effectiveFrom = effectiveFrom,
            revision = rateTableRepository.nextRevision(sellerType, effectiveFrom),
            baseRate = fields.baseRate,
            premiumRate = fields.premiumRate,
            lowTierCount = fields.lowTierCount,
            lowTierRate = fields.lowTierRate,
            premiumCountsTowardTier = fields.premiumCountsTowardTier,
            reason = reason,
            createdBy = adminId,
        )

        return Change(before = before, after = CommissionRateTableResponse.from(created))
    }

    private fun appendPremiumDistrictVersion(
        effectiveFrom: LocalDate,
        districts: List<Pair<String, String>>,
        reason: String?,
        adminId: UUID,
    ): Change<PremiumDistrictVersionResponse> {
        premiumDistrictRepository.lockVersions()
        val before = premiumDistrictRepository.findEffectiveVersion(effectiveFrom)?.let { premiumVersionResponse(it) }
        val created = CommissionPremiumDistrictVersionEntity.create(
            effectiveFrom = effectiveFrom,
            revision = premiumDistrictRepository.nextRevision(effectiveFrom),
            districts = districts,
            reason = reason,
            createdBy = adminId,
        )
        val items = districts.map { (sido, sigungu) -> PremiumDistrictItem(sido, sigungu) }

        return Change(before = before, after = PremiumDistrictVersionResponse.of(created, items))
    }

    private fun premiumVersionResponse(version: CommissionPremiumDistrictVersionEntity): PremiumDistrictVersionResponse =
        PremiumDistrictVersionResponse.from(
            version,
            premiumDistrictRepository.findDistricts(listOf(version.id.value))[version.id.value].orEmpty(),
        )
}
