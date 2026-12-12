package com.media.bus.reservation.contract.pricing

import com.media.bus.common.exceptions.BusinessException
import com.media.bus.reservation.contract.result.ContractResult
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertDoesNotThrow
import org.junit.jupiter.api.assertThrows
import java.math.BigDecimal

/** 판매 조건 스냅샷의 값 검증. 금액·비율·보너스 개월은 실제 판매 조건과 무관한 더미다 */
@DisplayName("PricingRule")
class PricingRuleTest {

    private val monthly = PlanTerms(3, listOf(tier(1, "0"), tier(3, "3"), tier(5, "11")))
    private val lumpSum = PlanTerms(5, listOf(tier(1, "1.5"), tier(5, "7.25")))

    private fun rule(
        plans: Map<PaymentPlan, PlanTerms> = mapOf(PaymentPlan.MONTHLY to monthly, PaymentPlan.LUMP_SUM to lumpSum),
        surcharge: String = "12345",
        surchargeMaxMonths: Int = 5,
        benefitMin: Int = 12,
        benefitMax: Int = 12,
        freeDesignChanges: Int = 3,
        noticeDays: Int = 17,
        billingAfter: Int = 2,
    ) = PricingRule(
        plans,
        BigDecimal(surcharge),
        surchargeMaxMonths,
        benefitMin,
        benefitMax,
        freeDesignChanges,
        noticeDays,
        billingAfter,
    )

    @Test
    fun `올바른 조건은 만들어진다`() {
        val rule = rule()

        assertThat(rule.termsOf(PaymentPlan.LUMP_SUM).bonusMonths).isEqualTo(5)
        assertThat(rule.benefitApplies(12)).isTrue()
        assertThat(rule.benefitApplies(11)).isFalse()
    }

    @Test
    fun `납부 방식이 빠지거나 보너스 개월이 범위 밖이면 거절한다`() {
        assertResult(ContractResult.PRICING_POLICY_INVALID_PLAN_TERMS) { rule(plans = mapOf(PaymentPlan.MONTHLY to monthly)) }
        assertResult(ContractResult.PRICING_POLICY_INVALID_PLAN_TERMS) {
            rule(plans = mapOf(PaymentPlan.MONTHLY to monthly.copy(bonusMonths = -1), PaymentPlan.LUMP_SUM to lumpSum))
        }
        assertResult(ContractResult.PRICING_POLICY_INVALID_PLAN_TERMS) {
            rule(plans = mapOf(PaymentPlan.MONTHLY to monthly.copy(bonusMonths = 13), PaymentPlan.LUMP_SUM to lumpSum))
        }
    }

    @Test
    fun `할인 구간이 1부터 시작하지 않거나 오름차순이 아니면 거절한다`() {
        val invalid = listOf(
            emptyList(),
            listOf(tier(3, "3")),
            listOf(tier(1, "0"), tier(5, "11"), tier(3, "3")),
            listOf(tier(1, "0"), tier(3, "3"), tier(3, "7")),
            List(21) { tier(it + 1, "1") },
        )

        invalid.forEach { tiers ->
            assertResult(ContractResult.PRICING_POLICY_INVALID_DISCOUNT_TIERS) {
                rule(plans = mapOf(PaymentPlan.MONTHLY to PlanTerms(3, tiers), PaymentPlan.LUMP_SUM to lumpSum))
            }
        }
    }

    @Test
    fun `할인율이 0~100 밖이거나 소수 3자리 이상이면 거절한다`() {
        listOf("-0.01", "100.01", "3.125").forEach { rate ->
            assertResult(ContractResult.PRICING_POLICY_INVALID_DISCOUNT_TIERS) {
                rule(plans = mapOf(PaymentPlan.MONTHLY to PlanTerms(3, listOf(tier(1, rate))), PaymentPlan.LUMP_SUM to lumpSum))
            }
        }
    }

    @Test
    fun `할인율 100과 소수 2자리는 받는다`() {
        assertDoesNotThrow {
            rule(plans = mapOf(PaymentPlan.MONTHLY to PlanTerms(3, listOf(tier(1, "100"))), PaymentPlan.LUMP_SUM to lumpSum))
            rule(plans = mapOf(PaymentPlan.MONTHLY to PlanTerms(3, listOf(tier(1, "3.10"))), PaymentPlan.LUMP_SUM to lumpSum))
        }
    }

    @Test
    fun `혜택 개월 범위가 뒤집혔거나 1~120 밖이면 거절한다`() {
        assertResult(ContractResult.PRICING_POLICY_INVALID_BENEFIT_RANGE) { rule(benefitMin = 13, benefitMax = 12) }
        assertResult(ContractResult.PRICING_POLICY_INVALID_BENEFIT_RANGE) { rule(benefitMin = 0) }
        assertResult(ContractResult.PRICING_POLICY_INVALID_BENEFIT_RANGE) { rule(benefitMax = 121) }
    }

    @Test
    fun `할증·시안·해지 값이 범위 밖이면 거절한다`() {
        listOf<() -> PricingRule>(
            { rule(surcharge = "-1") },
            { rule(surcharge = "12345.5") },
            { rule(surchargeMaxMonths = -1) },
            { rule(surchargeMaxMonths = 121) },
            { rule(freeDesignChanges = -1) },
            { rule(noticeDays = 366) },
            { rule(billingAfter = 13) },
        ).forEach { assertResult(ContractResult.PRICING_POLICY_INVALID_VALUE, it) }
    }

    @Test
    fun `단기 할증 개월이 혜택 개월과 겹치면 거절한다`() {
        assertResult(ContractResult.PRICING_POLICY_SURCHARGE_OVERLAPS_BENEFIT) { rule(surchargeMaxMonths = 12, benefitMin = 12) }
        assertResult(ContractResult.PRICING_POLICY_SURCHARGE_OVERLAPS_BENEFIT) {
            rule(surchargeMaxMonths = 20, benefitMin = 12, benefitMax = 24)
        }
    }

    @Test
    fun `할증 상한이 혜택 최소 개월보다 작거나 할증이 붙지 않으면 받는다`() {
        assertDoesNotThrow {
            rule(surchargeMaxMonths = 11, benefitMin = 12)
            rule(surcharge = "0", surchargeMaxMonths = 12, benefitMin = 12)
            rule(surchargeMaxMonths = 0, benefitMin = 1, benefitMax = 1)
        }
    }

    @Test
    fun `normalized 는 금액과 할인율을 저장 자릿수(소수 2자리)로 맞춘다`() {
        val rule = rule(surcharge = "12345").normalized()

        assertThat(rule.shortTermSurchargeMonthly).isEqualTo(BigDecimal("12345.00"))
        assertThat(rule.termsOf(PaymentPlan.MONTHLY).discountTiers.map { it.rate })
            .containsExactly(BigDecimal("0.00"), BigDecimal("3.00"), BigDecimal("11.00"))
        assertThat(rule.termsOf(PaymentPlan.LUMP_SUM).discountTiers.map { it.rate })
            .containsExactly(BigDecimal("1.50"), BigDecimal("7.25"))
    }

    @Test
    fun `할증 월액 0과 상한 개월 0은 할증을 끈 조건으로 받는다`() {
        val rule = rule(surcharge = "0", surchargeMaxMonths = 0)

        assertThat(rule.surchargeApplies(1)).isFalse()
    }

    private fun assertResult(expected: ContractResult, block: () -> Any) {
        val ex = assertThrows<BusinessException> { block() }
        assertThat(ex.result).isEqualTo(expected)
    }

    private fun tier(minPaidStops: Int, rate: String) = DiscountTier(minPaidStops, BigDecimal(rate))
}
