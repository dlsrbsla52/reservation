package com.media.bus.settlement.rate

import com.media.bus.common.exceptions.ServiceException
import com.media.bus.settlement.result.SettlementResult
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.EnumSource
import org.junit.jupiter.params.provider.ValueSource
import java.math.BigDecimal

@DisplayName("수수료율 결정 순서")
class CommissionRateResolverTest {

    private val policy = PolicyRate.Found(rateOf("2"))

    private fun rateOf(percent: String): CommissionRate = CommissionRate.of(BigDecimal(percent))

    @Test
    fun `오버라이드가 있으면 정책 요율보다 먼저 쓴다`() {
        val result = CommissionRateResolver.resolve(rateOf("1"), policy)

        assertThat(result).isEqualTo(RateResolution.Resolved(rateOf("1.00"), RateSource.OVERRIDE))
    }

    @Test
    fun `오버라이드가 없으면 정책 요율을 쓴다`() {
        val result = CommissionRateResolver.resolve(null, policy)

        assertThat(result).isEqualTo(RateResolution.Resolved(rateOf("2.00"), RateSource.POLICY))
    }

    @ParameterizedTest
    @EnumSource(HoldReason::class)
    fun `오버라이드도 정책 요율도 없으면 기본 요율 없이 보류한다`(reason: HoldReason) {
        val result = CommissionRateResolver.resolve(null, PolicyRate.Missing(reason))

        assertThat(result).isEqualTo(RateResolution.OnHold(reason))
    }

    @Test
    fun `0% 오버라이드도 유효한 요율이라 정책 요율보다 먼저 쓴다`() {
        val result = CommissionRateResolver.resolve(rateOf("0"), policy)

        assertThat(result).isEqualTo(RateResolution.Resolved(rateOf("0.00"), RateSource.OVERRIDE))
    }

    @Test
    fun `0% 오버라이드가 있으면 정책 요율이 없어도 보류하지 않는다`() {
        val result = CommissionRateResolver.resolve(rateOf("0"), PolicyRate.Missing(HoldReason.RATE_TABLE_MISSING))

        assertThat(result).isEqualTo(RateResolution.Resolved(rateOf("0.00"), RateSource.OVERRIDE))
    }

    @ParameterizedTest
    @ValueSource(strings = ["-0.01", "100.01"])
    fun `0 이상 100 이하가 아닌 요율은 거절한다`(rate: String) {
        val overrideError = assertThrows<ServiceException> { CommissionRateResolver.resolve(rateOf(rate), policy) }
        val policyError = assertThrows<ServiceException> {
            CommissionRateResolver.resolve(null, PolicyRate.Found(rateOf(rate)))
        }

        assertThat(overrideError.result).isEqualTo(SettlementResult.INVALID_COMMISSION_RATE)
        assertThat(policyError.result).isEqualTo(SettlementResult.INVALID_COMMISSION_RATE)
    }

    @ParameterizedTest
    @CsvSource("0, 0.00", "100, 100.00", "100.00, 100.00")
    fun `0과 100은 유효한 요율이다`(rate: String, expected: String) {
        val result = CommissionRateResolver.resolve(rateOf(rate), policy)

        assertThat(result).isEqualTo(RateResolution.Resolved(rateOf(expected), RateSource.OVERRIDE))
        assertThat(rateOf(rate).percent).isEqualTo(BigDecimal(expected))
    }

    @ParameterizedTest
    @ValueSource(strings = ["1", "1.0", "1.00", "1.000"])
    fun `소수 자릿수만 다른 요율은 같은 결과 객체가 된다`(rate: String) {
        val overrideResult = CommissionRateResolver.resolve(rateOf(rate), policy)
        val policyResult = CommissionRateResolver.resolve(null, PolicyRate.Found(rateOf(rate)))

        assertThat(overrideResult).isEqualTo(RateResolution.Resolved(rateOf("1.00"), RateSource.OVERRIDE))
        assertThat(policyResult).isEqualTo(RateResolution.Resolved(rateOf("1.00"), RateSource.POLICY))
    }

    @Test
    fun `소수 셋째 자리 이하가 있는 요율은 반올림하지 않는다`() {
        val result = CommissionRateResolver.resolve(rateOf("1.125"), policy)

        assertThat(result).isEqualTo(RateResolution.Resolved(rateOf("1.125"), RateSource.OVERRIDE))
        assertThat(rateOf("1.125").percent).isEqualTo(BigDecimal("1.125"))
    }
}
