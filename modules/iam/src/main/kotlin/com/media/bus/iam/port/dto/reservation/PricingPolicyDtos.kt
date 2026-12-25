package com.media.bus.iam.port.dto.reservation

import java.math.BigDecimal
import java.time.LocalDate
import java.time.OffsetDateTime
import java.util.*

/** 판매 조건 판 등록 요청 (`ContractPricingAdminPort` 입력). 납부 방식은 이름 문자열이고 enum 변환은 `app` 어댑터가 한다 */
data class CreatePricingPolicyRequest(
    val effectiveFrom: LocalDate,
    val shortTermSurchargeMonthly: BigDecimal,
    val shortTermMaxMonths: Int,
    val benefitMinMonths: Int,
    val benefitMaxMonths: Int,
    val freeDesignChangesPerYear: Int,
    val terminationNoticeDays: Int,
    val billingMonthsAfterTermination: Int,
    val plans: List<PricingPlanTerms>,
)

/** 납부 방식 하나의 보너스 개월과 할인 구간 */
data class PricingPlanTerms(
    val paymentPlan: String,
    val bonusMonths: Int,
    val discountTiers: List<PricingDiscountTier>,
)

/** 유상 정류장이 `minPaidStops`개 이상일 때의 할인율(%) */
data class PricingDiscountTier(
    val minPaidStops: Int,
    val discountRate: BigDecimal,
)

/** 판매 조건 판 (`ContractPricingAdminPort` 응답). 상태는 `SCHEDULED`·`CURRENT`·`SUPERSEDED` */
data class PricingPolicyInfo(
    val id: UUID,
    val effectiveFrom: LocalDate,
    val state: String,
    val shortTermSurchargeMonthly: BigDecimal,
    val shortTermMaxMonths: Int,
    val benefitMinMonths: Int,
    val benefitMaxMonths: Int,
    val freeDesignChangesPerYear: Int,
    val terminationNoticeDays: Int,
    val billingMonthsAfterTermination: Int,
    val plans: List<PricingPlanTerms>,
    val createdBy: UUID,
    val createdAt: OffsetDateTime,
)
