package com.media.bus.reservation.contract.dto.request

import com.media.bus.reservation.contract.pricing.DiscountTier
import com.media.bus.reservation.contract.pricing.PaymentPlan
import java.math.BigDecimal
import java.time.LocalDate

/** 판매 조건 판 등록 요청. 값 검증은 `ContractPricingPolicyFacade`가 `PricingRule`로 한다 */
data class CreatePricingPolicyRequest(
    val effectiveFrom: LocalDate,
    val shortTermSurchargeMonthly: BigDecimal,
    val shortTermMaxMonths: Int,
    val benefitMinMonths: Int,
    val benefitMaxMonths: Int,
    val freeDesignChangesPerYear: Int,
    val terminationNoticeDays: Int,
    val billingMonthsAfterTermination: Int,
    val plans: List<Plan>,
) {

    /** 납부 방식 하나의 보너스 개월과 할인 구간 */
    data class Plan(
        val paymentPlan: PaymentPlan,
        val bonusMonths: Int,
        val discountTiers: List<DiscountTier>,
    )
}
