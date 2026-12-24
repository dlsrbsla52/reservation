package com.media.bus.reservation.contract.service

import com.media.bus.reservation.reservation.dto.response.StopInfo
import com.media.bus.reservation.support.BookingTestEnv
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import java.math.BigDecimal
import java.time.OffsetDateTime

/** 시간대가 다른 요청도 한국 날짜로 개월을 센다 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@DisplayName("계약 기간과 총액 계산")
class ContractPeriodTest {

    private val env = BookingTestEnv.h2()

    @AfterAll
    fun tearDown() = env.close()

    @Test
    fun `개월 수로 등록하면 종료 일시를 한국 날짜로 센다`() {
        val start = OffsetDateTime.parse("2027-01-30T15:00:00Z")

        val contract = env.contracts.createContract(contractRequestOf(pricedStop(), start, months = 1))

        assertThat(contract.contractEndDate).isAtSameInstantAs(OffsetDateTime.parse("2027-02-28T00:00:00+09:00"))
    }

    @Test
    fun `총액을 비우면 한국 날짜로 센 개월 수에 단가를 곱한다`() {
        val start = OffsetDateTime.parse("2027-03-31T15:00:00Z")
        val end = OffsetDateTime.parse("2028-04-01T00:00:00+09:00")

        val contract = env.contracts.createContract(contractRequestOf(pricedStop(), start, end, totalAmount = null))

        assertThat(env.contracts.getContractDetail(contract.id).totalAmount).isEqualByComparingTo(BigDecimal("1200000"))
    }

    @Test
    fun `한 달이 안 되는 나머지는 그 달의 길이로 나눠 더한다`() {
        val start = OffsetDateTime.parse("2027-04-01T00:00:00+09:00")
        val end = OffsetDateTime.parse("2027-06-16T12:00:00+09:00")

        val contract = env.contracts.createContract(contractRequestOf(pricedStop(), start, end, totalAmount = null))

        assertThat(env.contracts.getContractDetail(contract.id).totalAmount).isEqualByComparingTo(BigDecimal("251666.67"))
    }

    private fun pricedStop(): StopInfo = env.stop().copy(unitPrice = BigDecimal("100000")).also(env::putStop)
}
