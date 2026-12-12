package com.media.bus.reservation.contract.pricing

import com.media.bus.common.exceptions.BusinessException
import com.media.bus.reservation.contract.result.ContractResult
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import java.math.BigDecimal
import java.util.*

/** 계약 금액 계산기. 금액·비율·보너스 개월은 실제 판매 조건과 무관한 더미다 */
@DisplayName("ContractPriceCalculator")
class ContractPriceCalculatorTest {

    private val rule = PricingRule(
        planTerms = mapOf(
            PaymentPlan.MONTHLY to PlanTerms(
                bonusMonths = 3,
                discountTiers = listOf(tier(1, "0"), tier(3, "3"), tier(5, "11")),
            ),
            PaymentPlan.LUMP_SUM to PlanTerms(
                bonusMonths = 5,
                discountTiers = listOf(tier(1, "1.5"), tier(5, "7.25")),
            ),
        ),
        shortTermSurchargeMonthly = BigDecimal("12345"),
        shortTermMaxMonths = 5,
        benefitMinMonths = 12,
        benefitMaxMonths = 12,
        freeDesignChangesPerYear = 3,
        terminationNoticeDays = 17,
        billingMonthsAfterTermination = 2,
    )

    @Nested
    @DisplayName("할인 구간")
    inner class DiscountTiers {

        @ParameterizedTest(name = "유상 {0}개 → {1}%")
        @CsvSource("1, 0.00", "2, 0.00", "3, 3.00", "4, 3.00", "5, 11.00")
        fun `월납은 유상 정류장 수 이하인 가장 큰 구간의 할인율을 쓴다`(paid: Int, expectedRate: String) {
            val quote = quote(PaymentPlan.MONTHLY, 12, paidLines(paid))

            assertThat(quote.paidStopCount).isEqualTo(paid)
            assertThat(quote.discountRate).isEqualTo(BigDecimal(expectedRate))
            assertThat(quote.lines).allMatch { it.discountRate == BigDecimal(expectedRate) }
        }

        @ParameterizedTest(name = "유상 {0}개 → {1}%")
        @CsvSource("1, 1.50", "2, 1.50", "3, 1.50", "4, 1.50", "5, 7.25")
        fun `일시납은 일시납 구간표를 따로 쓴다`(paid: Int, expectedRate: String) {
            val quote = quote(PaymentPlan.LUMP_SUM, 12, paidLines(paid))

            assertThat(quote.discountRate).isEqualTo(BigDecimal(expectedRate))
        }

        @Test
        fun `무상 정류장은 할인 개수에 넣지 않는다`() {
            val lines = paidLines(4) + line("250001", free = true)

            val quote = quote(PaymentPlan.MONTHLY, 12, lines)

            assertThat(quote.paidStopCount).isEqualTo(4)
            assertThat(quote.discountRate).isEqualTo(BigDecimal("3.00"))
        }
    }

    @Nested
    @DisplayName("납부 방식과 기간 보너스")
    inner class PlanAndBonus {

        @Test
        fun `월납 혜택 기간이면 월납 보너스 개월을 노출 개월에만 더한다`() {
            val quote = quote(PaymentPlan.MONTHLY, 12, paidLines(1))

            assertThat(quote.billableMonths).isEqualTo(12)
            assertThat(quote.bonusMonths).isEqualTo(3)
            assertThat(quote.exposureMonths).isEqualTo(15)
            assertThat(quote.saleTotal).isEqualTo(BigDecimal("1333332"))
        }

        @Test
        fun `일시납 혜택 기간이면 일시납 보너스 개월을 쓴다`() {
            val quote = quote(PaymentPlan.LUMP_SUM, 12, paidLines(1))

            assertThat(quote.bonusMonths).isEqualTo(5)
            assertThat(quote.exposureMonths).isEqualTo(17)
            assertThat(quote.billableMonths).isEqualTo(12)
        }
    }

    @Nested
    @DisplayName("계약 개월 수 경계")
    inner class TermBoundaries {

        @ParameterizedTest(name = "{0}개월 → 할증 {1}, 할인 {2}%, 보너스 {3}, 무료 시안 변경 {4}")
        @CsvSource(
            "5, 12345, 0.00, 0, 0",
            "6, 0, 0.00, 0, 0",
            "11, 0, 0.00, 0, 0",
            "12, 0, 3.00, 3, 3",
            "13, 0, 0.00, 0, 0",
        )
        fun `단기 할증은 상한 개월 이하에만 붙고 혜택은 혜택 범위 안에서만 준다`(
            months: Int,
            surcharge: String,
            rate: String,
            bonus: Int,
            freeDesignChanges: Int,
        ) {
            val quote = quote(PaymentPlan.MONTHLY, months, paidLines(3))

            assertThat(quote.surchargeMonthly).isEqualTo(BigDecimal(surcharge))
            assertThat(quote.benefitApplied).isEqualTo(bonus > 0)
            assertThat(quote.discountRate).isEqualTo(BigDecimal(rate))
            assertThat(quote.bonusMonths).isEqualTo(bonus)
            assertThat(quote.exposureMonths).isEqualTo(months + bonus)
            assertThat(quote.freeDesignChanges).isEqualTo(freeDesignChanges)
            assertThat(quote.lines).allMatch { it.surchargeMonthly == BigDecimal(surcharge) }
        }

        @Test
        fun `단기 할증은 정류장마다 정가 월액에 더해 청구 개월만큼 곱한다`() {
            val quote = quote(PaymentPlan.MONTHLY, 5, listOf(line("111111"), line("222223")))

            assertThat(quote.lines.map { it.discountedMonthlyPrice })
                .containsExactly(BigDecimal("123456"), BigDecimal("234568"))
            assertThat(quote.lines.map { it.saleTotal }).containsExactly(BigDecimal("617280"), BigDecimal("1172840"))
            assertThat(quote.saleTotal).isEqualTo(BigDecimal("1790120"))
            assertThat(quote.listTotal).isEqualTo(quote.saleTotal)
        }

        @Test
        fun `단기 할증 상한 개월이 0이면 할증을 붙이지 않는다`() {
            val noSurcharge = rule.copy(shortTermMaxMonths = 0)

            val quote = ContractPriceCalculator.quote(noSurcharge, PaymentPlan.MONTHLY, 1, paidLines(1))

            assertThat(quote.surchargeMonthly).isEqualTo(BigDecimal.ZERO)
            assertThat(quote.saleTotal).isEqualTo(BigDecimal("111111"))
        }

        @Test
        fun `무료 시안 변경은 혜택 기간의 계약 연수만큼 준다`() {
            val longBenefit = rule.copy(benefitMinMonths = 12, benefitMaxMonths = 24)

            val thirteen = ContractPriceCalculator.quote(longBenefit, PaymentPlan.MONTHLY, 13, paidLines(1))
            val twentyFour = ContractPriceCalculator.quote(longBenefit, PaymentPlan.MONTHLY, 24, paidLines(1))

            assertThat(thirteen.freeDesignChanges).isEqualTo(6)
            assertThat(twentyFour.freeDesignChanges).isEqualTo(6)
        }

        @ParameterizedTest(name = "{0}개월")
        @CsvSource("0", "-1", "121")
        fun `계약 개월 수가 1~120 밖이면 거절한다`(months: Int) {
            val ex = assertThrows<BusinessException> { quote(PaymentPlan.MONTHLY, months, paidLines(1)) }

            assertThat(ex.result).isEqualTo(ContractResult.CONTRACT_INVALID_TERM_MONTHS)
        }
    }

    @Nested
    @DisplayName("무상 정류장")
    inner class FreeStops {

        @Test
        fun `무상 줄은 정가 월액만 남기고 금액이 모두 0이라 줄 합계와 묶음 합계가 같다`() {
            val free = line("250001", free = true)
            val lines = listOf(line("111111"), free, line("222223"), line("123457"))

            val quote = quote(PaymentPlan.MONTHLY, 12, lines)

            val freeLine = quote.lines[1]
            assertThat(freeLine.stopId).isEqualTo(free.stopId)
            assertThat(freeLine.free).isTrue()
            assertThat(freeLine.listMonthlyPrice).isEqualTo(BigDecimal("250001"))
            assertThat(freeLine.surchargeMonthly).isEqualTo(BigDecimal.ZERO)
            assertThat(freeLine.discountRate).isEqualTo(BigDecimal("0.00"))
            assertThat(freeLine.discountedMonthlyPrice).isEqualTo(BigDecimal.ZERO)
            assertThat(freeLine.listTotal).isEqualTo(BigDecimal.ZERO)
            assertThat(freeLine.saleTotal).isEqualTo(BigDecimal.ZERO)
            assertThat(quote.lines.map { it.discountedMonthlyPrice })
                .containsExactly(BigDecimal("107777"), BigDecimal.ZERO, BigDecimal("215556"), BigDecimal("119753"))
            assertThat(quote.listTotal).isEqualTo(BigDecimal("5481492")).isEqualTo(quote.lines.sumOf { it.listTotal })
            assertThat(quote.saleTotal).isEqualTo(BigDecimal("5317032")).isEqualTo(quote.lines.sumOf { it.saleTotal })
            assertThat(quote.discountTotal).isEqualTo(BigDecimal("164460"))
        }

        @Test
        fun `무상 줄에는 단기 할증도 붙지 않는다`() {
            val quote = quote(PaymentPlan.MONTHLY, 5, listOf(line("111111"), line("250001", free = true)))

            assertThat(quote.lines.map { it.surchargeMonthly }).containsExactly(BigDecimal("12345"), BigDecimal.ZERO)
            assertThat(quote.listTotal).isEqualTo(BigDecimal("617280"))
            assertThat(quote.discountTotal).isEqualTo(BigDecimal.ZERO)
        }

        @Test
        fun `전부 무상이면 거절한다`() {
            val ex = assertThrows<BusinessException> {
                quote(PaymentPlan.MONTHLY, 12, listOf(line("111111", free = true), line("222223", free = true)))
            }

            assertThat(ex.result).isEqualTo(ContractResult.CONTRACT_PAID_STOP_REQUIRED)
        }

        @Test
        fun `정류장이 하나도 없으면 거절한다`() {
            val ex = assertThrows<BusinessException> { quote(PaymentPlan.MONTHLY, 12, emptyList()) }

            assertThat(ex.result).isEqualTo(ContractResult.CONTRACT_PAID_STOP_REQUIRED)
        }
    }

    @Nested
    @DisplayName("원 미만 처리")
    inner class Rounding {

        @Test
        fun `할인 후 월 금액의 원 미만을 버린 뒤 청구 개월을 곱한다`() {
            val quote = quote(PaymentPlan.MONTHLY, 12, List(3) { line("123457") })

            val first = quote.lines.first()
            assertThat(first.discountedMonthlyPrice).isEqualTo(BigDecimal("119753"))
            assertThat(first.saleTotal).isEqualTo(BigDecimal("1437036"))
            assertThat(first.listTotal).isEqualTo(BigDecimal("1481484"))
            assertThat(quote.saleTotal).isEqualTo(BigDecimal("4311108"))
            assertThat(quote.discountTotal).isEqualTo(BigDecimal("133344"))
        }

        @Test
        fun `소수 할인율도 원 미만을 버린다`() {
            val quote = quote(PaymentPlan.LUMP_SUM, 12, listOf(line("123457")))

            assertThat(quote.lines.single().discountedMonthlyPrice).isEqualTo(BigDecimal("121605"))
            assertThat(quote.saleTotal).isEqualTo(BigDecimal("1459260"))
        }

        @Test
        fun `소수 자리가 0인 정가는 원 단위로 맞춰 쓴다`() {
            val quote = quote(PaymentPlan.MONTHLY, 1, listOf(line("123457.00")))

            assertThat(quote.lines.single().listMonthlyPrice).isEqualTo(BigDecimal("123457"))
        }

        @ParameterizedTest(name = "정가 {0}")
        @CsvSource("0", "-1", "123457.5")
        fun `정가 월액이 0 이하이거나 원 미만이 있으면 거절한다`(price: String) {
            val ex = assertThrows<BusinessException> { quote(PaymentPlan.MONTHLY, 12, listOf(line(price))) }

            assertThat(ex.result).isEqualTo(ContractResult.CONTRACT_INVALID_LIST_PRICE)
        }
    }

    private fun quote(
        plan: PaymentPlan,
        months: Int,
        lines: List<PriceLine>,
    ): ContractQuote =
        ContractPriceCalculator.quote(rule, plan, months, lines)

    private fun paidLines(count: Int): List<PriceLine> = List(count) { line("111111") }

    private fun line(price: String, free: Boolean = false) = PriceLine(UUID.randomUUID(), BigDecimal(price), free)

    private fun tier(minPaidStops: Int, rate: String) = DiscountTier(minPaidStops, BigDecimal(rate))
}
