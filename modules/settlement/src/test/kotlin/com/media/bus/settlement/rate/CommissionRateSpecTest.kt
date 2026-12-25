package com.media.bus.settlement.rate

import com.media.bus.common.exceptions.ServiceException
import com.media.bus.settlement.result.SettlementResult
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.ValueSource
import java.math.BigDecimal
import java.math.RoundingMode

@DisplayName("수수료율 값 완료 조건")
class CommissionRateSpecTest {

    private fun rate(percent: String): CommissionRate = CommissionRate.of(BigDecimal(percent))

    private fun salariedRule(
        base: String,
        premium: String,
        lowTier: String,
    ) = SalariedRule(
        baseRate = rate(base),
        premiumRate = rate(premium),
        lowTierCount = 3,
        lowTierRate = rate(lowTier),
        premiumCountsTowardTier = false,
    )

    @ParameterizedTest
    @ValueSource(strings = ["0", "0.01", "50", "99.99", "100", "100.00"])
    fun `0 이상 100 이하인 요율은 만들어진다`(percent: String) {
        assertThat(rate(percent).percent).isEqualByComparingTo(percent)
    }

    @ParameterizedTest
    @ValueSource(strings = ["-0.01", "100.01"])
    fun `0 이상 100 이하가 아닌 요율은 만들 때 거절한다`(percent: String) {
        val error = assertThrows<ServiceException> { CommissionRate.of(BigDecimal(percent)) }

        assertThat(error.result).isEqualTo(SettlementResult.INVALID_COMMISSION_RATE)
    }

    @ParameterizedTest
    @ValueSource(strings = ["1", "1.0", "1.00", "1.000"])
    fun `소수 자릿수만 다른 요율은 같고 소수 둘째 자리로 맞춘다`(percent: String) {
        val result = rate(percent)

        assertThat(result == rate("1")).isTrue()
        assertThat(result.percent).isEqualTo(BigDecimal("1.00"))
        assertThat(result.percent.scale()).isEqualTo(2)
    }

    @Test
    fun `소수 셋째 자리가 있는 요율은 반올림하지 않는다`() {
        assertThat(rate("1.125").percent).isEqualByComparingTo("1.125")
    }

    @Test
    fun `자릿수만 다른 요율로 만든 대행사 요율표는 같다`() {
        assertThat(AgencyRule(rate("4.000"))).isEqualTo(AgencyRule(rate("4")))
    }

    @Test
    fun `자릿수만 다른 요율로 만든 인센티브형 요율표는 같다`() {
        val scaled = IncentiveRule(baseRate = rate("2.0"), premiumRate = rate("3.000"))

        assertThat(scaled).isEqualTo(IncentiveRule(baseRate = rate("2"), premiumRate = rate("3")))
    }

    @Test
    fun `자릿수만 다른 요율로 만든 급여형 요율표는 같다`() {
        val scaled = salariedRule(base = "2.0", premium = "3.000", lowTier = "1.00")

        assertThat(scaled).isEqualTo(salariedRule(base = "2", premium = "3", lowTier = "1"))
    }

    @ParameterizedTest
    @CsvSource("DOWN, 125", "UP, 126")
    fun `소수 요율을 먼저 반올림하지 않고 곱한 뒤 원 단위로 맞춘다`(rounding: RoundingMode, expected: String) {
        val amount = CommissionAmount.of(BigDecimal("10001"), rate("1.25"), rounding)

        assertThat(amount).isEqualByComparingTo(expected)
    }
}
