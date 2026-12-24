package com.media.bus.stop.support

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertTimeoutPreemptively
import java.math.BigDecimal
import java.math.BigInteger
import java.time.Duration

/** 단가가 0보다 큰 13자리 이하 정수 원인지 판정하는 규칙을 확인한다 */
@DisplayName("정수 원 판정")
class WholeWonSpecTest {

    @Test
    fun `0보다 큰 정수 원은 표기가 달라도 13자리까지 된다`() {
        val valid = listOf("1", "1200000", "1200000.00", "1.2E+6", "9999999999999", "9999999999999.00")

        assertThat(valid.filterNot { WholeWon.isValid(BigDecimal(it)) }).isEmpty()
    }

    @Test
    fun `0과 음수는 안 된다`() {
        val invalid = listOf("0", "0.00", "-1", "-1200000", "-0.01")

        assertThat(invalid.filter { WholeWon.isValid(BigDecimal(it)) }).isEmpty()
    }

    @Test
    fun `원 단위 아래가 있으면 안 된다`() {
        val invalid = listOf("0.01", "1000.5")

        assertThat(invalid.filter { WholeWon.isValid(BigDecimal(it)) }).isEmpty()
    }

    @Test
    fun `정수 부분이 14자리 이상이면 표기가 달라도 안 된다`() {
        val invalid = listOf("10000000000000", "10000000000000.00", "1E+13")

        assertThat(invalid.filter { WholeWon.isValid(BigDecimal(it)) }).isEmpty()
    }

    @Test
    fun `지수가 아주 큰 값은 1초 안에 거절한다`() {
        val huge = BigDecimal(BigInteger.ONE, -2_147_483_647)

        val valid = assertTimeoutPreemptively(Duration.ofSeconds(1)) { WholeWon.isValid(huge) }

        assertThat(valid).isFalse()
    }
}
