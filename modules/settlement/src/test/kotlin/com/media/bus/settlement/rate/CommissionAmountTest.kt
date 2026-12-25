package com.media.bus.settlement.rate

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import java.math.BigDecimal
import java.math.RoundingMode

@DisplayName("원 단위 수수료 계산")
class CommissionAmountTest {

    private fun rateOf(percent: String): CommissionRate = CommissionRate.of(BigDecimal(percent))

    @ParameterizedTest
    @CsvSource("DOWN, 0", "UP, 1", "HALF_UP, 1", "HALF_DOWN, 0")
    fun `원 미만은 넘겨받은 끝전 방식으로 처리한다`(rounding: RoundingMode, expected: String) {
        val amount = CommissionAmount.of(BigDecimal("50"), rateOf("1"), rounding)

        assertThat(amount).isEqualByComparingTo(expected)
    }

    @Test
    fun `소수 자릿수가 있는 공급가도 원 단위로 돌려준다`() {
        val amount = CommissionAmount.of(BigDecimal("11000.00"), rateOf("1"), RoundingMode.DOWN)

        assertThat(amount).isEqualTo(BigDecimal("110"))
    }

    @ParameterizedTest
    @CsvSource("0.5, 500", "1.125, 1125", "99.99, 99990")
    fun `소수 요율은 자릿수를 줄이지 않고 곱한다`(percent: String, expected: String) {
        val amount = CommissionAmount.of(BigDecimal("100000"), rateOf(percent), RoundingMode.DOWN)

        assertThat(amount).isEqualTo(BigDecimal(expected))
    }
}
