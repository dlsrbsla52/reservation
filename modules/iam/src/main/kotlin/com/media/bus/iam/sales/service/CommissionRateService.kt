package com.media.bus.iam.sales.service

import com.media.bus.common.exceptions.BusinessException
import com.media.bus.iam.auth.result.AuthResult
import com.media.bus.iam.sales.dto.*
import com.media.bus.iam.sales.entity.CommissionPremiumDistrictVersionEntity
import com.media.bus.iam.sales.entity.CommissionRateTableEntity
import com.media.bus.iam.sales.entity.SalesAgencyRateEntity
import com.media.bus.iam.sales.entity.enums.SellerType
import com.media.bus.iam.sales.repository.CommissionPremiumDistrictRepository
import com.media.bus.iam.sales.repository.CommissionRateTableRepository
import com.media.bus.iam.sales.repository.SalesAgencyRateRepository
import com.media.bus.iam.sales.repository.SalesAgencyRepository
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
) {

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
    fun createRateTable(request: CreateCommissionRateTableRequest, adminId: UUID): VersionChange<CommissionRateTableResponse> {
        salesCalendar.requireOpen(request.effectiveFrom)
        val tierFields = listOf(request.lowTierCount, request.lowTierRate, request.premiumCountsTowardTier)
        when (request.sellerType) {
            SellerType.SALARIED -> if (tierFields.any { it == null }) {
                throw BusinessException(AuthResult.COMMISSION_RATE_TABLE_FIELD_REQUIRED)
            }
            SellerType.INCENTIVE -> if (tierFields.any { it != null }) {
                throw BusinessException(AuthResult.COMMISSION_RATE_TABLE_FIELD_NOT_ALLOWED)
            }
        }
        rateTableRepository.lockSellerType(request.sellerType)
        val before = rateTableRepository.findEffective(request.sellerType, request.effectiveFrom)
            ?.let(CommissionRateTableResponse::from)
        val created = CommissionRateTableEntity.create(
            sellerType = request.sellerType,
            effectiveFrom = request.effectiveFrom,
            revision = rateTableRepository.nextRevision(request.sellerType, request.effectiveFrom),
            baseRate = request.baseRate,
            premiumRate = request.premiumRate,
            lowTierCount = request.lowTierCount,
            lowTierRate = request.lowTierRate,
            premiumCountsTowardTier = request.premiumCountsTowardTier,
            reason = request.reason,
            createdBy = adminId,
        )
        return VersionChange(before = before, after = CommissionRateTableResponse.from(created))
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
    fun createPremiumDistrictVersion(
        request: CreatePremiumDistrictVersionRequest,
        adminId: UUID,
    ): VersionChange<PremiumDistrictVersionResponse> {
        salesCalendar.requireOpen(request.effectiveFrom)
        val districts = request.districts.map { it.sidoCode.trim() to it.sigunguCode.trim() }
        if (districts.toSet().size != districts.size) {
            throw BusinessException(AuthResult.PREMIUM_DISTRICT_DUPLICATED)
        }
        premiumDistrictRepository.lockVersions()
        val before = premiumDistrictRepository.findEffectiveVersion(request.effectiveFrom)?.let { premiumVersionResponse(it) }
        val created = CommissionPremiumDistrictVersionEntity.create(
            effectiveFrom = request.effectiveFrom,
            revision = premiumDistrictRepository.nextRevision(request.effectiveFrom),
            districts = districts,
            reason = request.reason,
            createdBy = adminId,
        )
        val items = districts.map { (sido, sigungu) -> PremiumDistrictItem(sido, sigungu) }
        return VersionChange(before = before, after = PremiumDistrictVersionResponse.of(created, items))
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
    ): VersionChange<SalesAgencyRateResponse> {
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
        return VersionChange(before = before, after = SalesAgencyRateResponse.from(created))
    }

    private fun premiumVersionResponse(version: CommissionPremiumDistrictVersionEntity): PremiumDistrictVersionResponse =
        PremiumDistrictVersionResponse.from(version, premiumDistrictRepository.findDistricts(listOf(version.id.value))[version.id.value].orEmpty())
}
