package com.media.bus.iam.sales.service

import com.media.bus.iam.admin.repository.ContractCommissionOverrideRepository
import com.media.bus.iam.sales.entity.CommissionRateTableEntity
import com.media.bus.iam.sales.entity.enums.SellerType
import com.media.bus.iam.sales.query.*
import com.media.bus.iam.sales.repository.CommissionPremiumDistrictRepository
import com.media.bus.iam.sales.repository.CommissionRateTableRepository
import com.media.bus.iam.sales.repository.SalesAgencyRateRepository
import com.media.bus.iam.sales.repository.SellerTypePeriodRepository
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.LocalDate
import java.util.*

/** 정산이 읽는 수수료 정책 조회 공개 진입점. 쓰지 않는다 */
@Service
class CommissionPolicyQueryService(
    private val rateTableRepository: CommissionRateTableRepository,
    private val premiumDistrictRepository: CommissionPremiumDistrictRepository,
    private val agencyRateRepository: SalesAgencyRateRepository,
    private val sellerTypePeriodRepository: SellerTypePeriodRepository,
    private val overrideRepository: ContractCommissionOverrideRepository,
) {

    private val log = LoggerFactory.getLogger(javaClass)

    /** 기준일에 적용되는 유형별 요율표와 할증 자치구 목록을 돌려준다 */
    @Transactional(readOnly = true)
    fun rateTablesOn(date: LocalDate): CommissionRateTablesOn {
        val premiumVersion = premiumDistrictRepository.findEffectiveVersion(date)
        val districts = premiumVersion?.let { premiumDistrictRepository.findDistricts(listOf(it.id.value))[it.id.value] }.orEmpty()

        return CommissionRateTablesOn(
            date = date,
            incentive = rateTableRepository.findEffective(SellerType.INCENTIVE, date)?.toIncentiveView(),
            salaried = rateTableRepository.findEffective(SellerType.SALARIED, date)?.toSalariedView(),
            premiumDistricts = premiumVersion?.let { version ->
                PremiumDistrictSetView(
                    id = version.id.value,
                    effectiveFrom = version.effectiveFrom,
                    districts = districts.map { DistrictKey(it.sidoCode, it.sigunguCode) },
                )
            },
        )
    }

    /** 기준일에 적용되는 대행사별 고정 요율을 돌려준다. 판이 없는 대행사는 빠진다 */
    @Transactional(readOnly = true)
    fun agencyRatesOn(agencyIds: Collection<UUID>, date: LocalDate): Map<UUID, AgencyRateView> =
        agencyRateRepository.findEffective(agencyIds.toSet(), date).mapValues { (agencyId, rate) ->
            AgencyRateView(id = rate.id.value, agencyId = agencyId, rate = rate.rate, effectiveFrom = rate.effectiveFrom)
        }

    /** 기준일에 적용되는 회원별 판매자 유형을 돌려준다. 기간이 없는 회원은 빠진다 */
    @Transactional(readOnly = true)
    fun sellerTypesOn(memberIds: Collection<UUID>, date: LocalDate): Map<UUID, SellerTypeView> =
        sellerTypePeriodRepository.findCoveringDate(memberIds.toSet(), date)
            .groupBy { it.memberId }
            .mapValues { (memberId, periods) ->
                if (periods.size > 1) {
                    log.error("[CommissionPolicyQueryService] 판매자 유형 기간이 겹침. memberId={}, date={}, count={}", memberId, date, periods.size)
                }

                val period = periods.last()
                SellerTypeView(period.id.value, memberId, period.sellerType, period.effectiveFrom, period.effectiveTo)
            }

    /** 계약별 수수료 오버라이드 요율을 돌려준다(없는 계약은 빠진다). 레거시 admin 저장소를 직접 읽는 CM-7 전 임시 진입점이다 */
    @Transactional(readOnly = true)
    fun overrides(contractIds: Collection<UUID>): Map<UUID, ContractOverrideView> =
        overrideRepository.findAllByContractIds(contractIds.toSet())
            .associate { it.contractId to ContractOverrideView(contractId = it.contractId, rate = it.commissionRate) }

    private fun CommissionRateTableEntity.toIncentiveView() = IncentiveRateTableView(
        id = id.value,
        effectiveFrom = effectiveFrom,
        baseRate = baseRate,
        premiumRate = premiumRate,
    )

    private fun CommissionRateTableEntity.toSalariedView(): SalariedRateTableView? {
        val count = lowTierCount
        val lowRate = lowTierRate
        val countsTowardTier = premiumCountsTowardTier

        if (count == null || lowRate == null || countsTowardTier == null) {
            log.error("[CommissionPolicyQueryService] 급여형 요율표에 필수 칸이 비어 있음. rateTableId={}", id.value)

            return null
        }

        return SalariedRateTableView(
            id = id.value,
            effectiveFrom = effectiveFrom,
            baseRate = baseRate,
            lowTierCount = count,
            lowTierRate = lowRate,
            premiumRate = premiumRate,
            premiumCountsTowardTier = countsTowardTier,
        )
    }
}
