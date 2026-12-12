package com.media.bus.iam.sales.query

import com.media.bus.iam.sales.entity.enums.SellerType
import java.math.BigDecimal
import java.time.LocalDate
import java.util.*

/** 기준일에 적용되는 유형별 요율표와 할증 자치구 목록. 판이 없으면 null이고, 정산은 그 줄을 보류한다 */
data class CommissionRateTablesOn(
    val date: LocalDate,
    val incentive: IncentiveRateTableView?,
    val salaried: SalariedRateTableView?,
    val premiumDistricts: PremiumDistrictSetView?,
)

/** 인센티브형 요율표 판 */
data class IncentiveRateTableView(
    val id: UUID,
    val effectiveFrom: LocalDate,
    val baseRate: BigDecimal,
    val premiumRate: BigDecimal,
)

/** 급여형 요율표 판. baseRate는 하위 구간 밖 정류장 요율이다 */
data class SalariedRateTableView(
    val id: UUID,
    val effectiveFrom: LocalDate,
    val baseRate: BigDecimal,
    val lowTierCount: Int,
    val lowTierRate: BigDecimal,
    val premiumRate: BigDecimal,
    val premiumCountsTowardTier: Boolean,
)

/** 할증 자치구 목록 판 */
data class PremiumDistrictSetView(
    val id: UUID,
    val effectiveFrom: LocalDate,
    val districts: List<DistrictKey>,
)

/** 시도·자치구 키. 형식은 정류장 등급표의 시도·자치구 값과 같다 */
data class DistrictKey(
    val sidoCode: String,
    val sigunguCode: String,
)

/** 기준일에 적용되는 대행사 고정 요율 판 */
data class AgencyRateView(
    val id: UUID,
    val agencyId: UUID,
    val rate: BigDecimal,
    val effectiveFrom: LocalDate,
)

/** 기준일에 적용되는 직원 판매자 유형 기간 */
data class SellerTypeView(
    val periodId: UUID,
    val memberId: UUID,
    val sellerType: SellerType,
    val effectiveFrom: LocalDate,
    val effectiveTo: LocalDate?,
)

/** 계약별 수수료 오버라이드 요율. 레거시 오버라이드를 그대로 옮기는 CM-7 전 임시 계약이다 */
data class ContractOverrideView(
    val contractId: UUID,
    val rate: BigDecimal,
)
