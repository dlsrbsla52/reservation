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

    @ParameterizedTest
    @CsvSource("DOWN, 0", "UP, 1", "HALF_UP, 1", "HALF_DOWN, 0")
    fun `원 미만은 넘겨받은 끝전 방식으로 처리한다`(rounding: RoundingMode, expected: String) {
        val amount = CommissionAmount.of(BigDecimal("50"), BigDecimal("1"), rounding)

        assertThat(amount).isEqualByComparingTo(expected)
    }

    @Test
    fun `소수 자릿수가 있는 공급가도 원 단위로 돌려준다`() {
        val amount = CommissionAmount.of(BigDecimal("11000.00"), BigDecimal("1"), RoundingMode.DOWN)

        assertThat(amount).isEqualTo(BigDecimal("110"))
    }
}
