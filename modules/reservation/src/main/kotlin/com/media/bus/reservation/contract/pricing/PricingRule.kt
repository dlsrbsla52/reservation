package com.media.bus.reservation.contract.pricing

import com.media.bus.common.exceptions.BusinessException
import com.media.bus.reservation.contract.result.ContractResult
import java.math.BigDecimal

/** 유상 정류장이 [minPaidStops]개 이상일 때 정가에 적용하는 할인율(%) */
data class DiscountTier(
    val minPaidStops: Int,
    val rate: BigDecimal,
)

/** 납부 방식 하나의 보너스 개월과 할인 구간 */
data class PlanTerms(
    val bonusMonths: Int,
    val discountTiers: List<DiscountTier>,
) {

    /** 유상 정류장 수 이하인 가장 큰 구간의 할인율을 고른다. */
    fun discountRateFor(paidStopCount: Int): BigDecimal =
        discountTiers.lastOrNull { it.minPaidStops <= paidStopCount }?.rate
            ?: throw BusinessException(ContractResult.PRICING_POLICY_INVALID_DISCOUNT_TIERS)
}

/** 계약 금액을 정하는 판매 조건 스냅샷. 값은 관리자가 등록한 판에서만 오고 기본값을 두지 않는다. */
data class PricingRule(
    val planTerms: Map<PaymentPlan, PlanTerms>,
    val shortTermSurchargeMonthly: BigDecimal,
    val shortTermMaxMonths: Int,
    val benefitMinMonths: Int,
    val benefitMaxMonths: Int,
    val freeDesignChangesPerYear: Int,
    val terminationNoticeDays: Int,
    val billingMonthsAfterTermination: Int,
) {

    init {
        if (planTerms.keys != PaymentPlan.entries.toSet() || planTerms.values.any { it.bonusMonths !in 0..MAX_BONUS_MONTHS }) {
            throw BusinessException(ContractResult.PRICING_POLICY_INVALID_PLAN_TERMS)
        }

        if (planTerms.values.any { !validTiers(it.discountTiers) }) {
            throw BusinessException(ContractResult.PRICING_POLICY_INVALID_DISCOUNT_TIERS)
        }

        if (benefitMinMonths < 1 || benefitMinMonths > benefitMaxMonths || benefitMaxMonths > ContractPriceCalculator.MAX_TERM_MONTHS) {
            throw BusinessException(ContractResult.PRICING_POLICY_INVALID_BENEFIT_RANGE)
        }

        if (!validValues()) {
            throw BusinessException(ContractResult.PRICING_POLICY_INVALID_VALUE)
        }

        if (shortTermSurchargeMonthly.signum() > 0 && shortTermMaxMonths >= benefitMinMonths) {
            throw BusinessException(ContractResult.PRICING_POLICY_SURCHARGE_OVERLAPS_BENEFIT)
        }
    }

    /** 금액과 할인율을 DB 저장 자릿수(소수 2자리)로 맞춘 사본을 돌려준다. 등록 응답이 조회 응답과 같은 형식이 된다. */
    fun normalized(): PricingRule = copy(
        planTerms = planTerms.mapValues { (_, terms) ->
            terms.copy(discountTiers = terms.discountTiers.map { it.copy(rate = it.rate.setScale(STORED_SCALE)) })
        },
        shortTermSurchargeMonthly = shortTermSurchargeMonthly.setScale(STORED_SCALE),
    )

    /** 납부 방식의 보너스 개월과 할인 구간을 꺼낸다. */
    fun termsOf(plan: PaymentPlan): PlanTerms =
        planTerms[plan] ?: throw BusinessException(ContractResult.PRICING_POLICY_INVALID_PLAN_TERMS)

    /** 혜택(할인·보너스 개월·무료 시안 변경)은 계약 개월 수가 혜택 범위 안일 때만 준다. */
    fun benefitApplies(termMonths: Int): Boolean = termMonths in benefitMinMonths..benefitMaxMonths

    /** 단기 할증은 계약 개월 수가 상한 개월 이하일 때 붙는다. 상한이 0이면 붙지 않고, 혜택 범위와는 겹치지 않는다. */
    fun surchargeApplies(termMonths: Int): Boolean = termMonths <= shortTermMaxMonths

    private fun validTiers(tiers: List<DiscountTier>): Boolean =
        tiers.size in 1..MAX_DISCOUNT_TIERS &&
            tiers.first().minPaidStops == 1 &&
            tiers.zipWithNext().all { (lower, upper) -> lower.minPaidStops < upper.minPaidStops } &&
            tiers.all { it.rate.signum() >= 0 && it.rate <= HUNDRED && it.rate.stripTrailingZeros().scale() <= 2 }

    private fun validValues(): Boolean =
        shortTermSurchargeMonthly.signum() >= 0 &&
            shortTermSurchargeMonthly < MAX_AMOUNT &&
            isWholeWon(shortTermSurchargeMonthly) &&
            shortTermMaxMonths in 0..ContractPriceCalculator.MAX_TERM_MONTHS &&
            freeDesignChangesPerYear in 0..MAX_FREE_DESIGN_CHANGES_PER_YEAR &&
            terminationNoticeDays in 0..MAX_TERMINATION_NOTICE_DAYS &&
            billingMonthsAfterTermination in 0..MAX_BILLING_MONTHS_AFTER_TERMINATION

    companion object {

        const val MAX_BONUS_MONTHS = 12
        const val MAX_DISCOUNT_TIERS = 20
        const val MAX_FREE_DESIGN_CHANGES_PER_YEAR = 100
        const val MAX_TERMINATION_NOTICE_DAYS = 365
        const val MAX_BILLING_MONTHS_AFTER_TERMINATION = 12

        private const val STORED_SCALE = 2

        private val HUNDRED = BigDecimal(100)
        private val MAX_AMOUNT = BigDecimal.TEN.pow(13)

        /** 원 미만 자릿수가 없는 금액인지 확인한다. */
        fun isWholeWon(amount: BigDecimal): Boolean = amount.stripTrailingZeros().scale() <= 0
    }
}
