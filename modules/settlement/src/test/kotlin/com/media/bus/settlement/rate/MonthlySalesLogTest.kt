package com.media.bus.settlement.rate

import com.media.bus.common.exceptions.ServiceException
import com.media.bus.common.test.LogCapture
import org.apache.logging.log4j.Level
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.math.BigDecimal
import java.time.OffsetDateTime
import java.util.*

@DisplayName("판매 묶음을 거절할 때 남기는 로그")
class MonthlySalesLogTest {

    private val sellerId = UUID.fromString("00000000-0000-7000-9000-000000000001")
    private val validId = UUID.fromString("00000000-0000-7000-8000-000000000001")
    private val invalidId = UUID.fromString("00000000-0000-7000-8000-000000000002")

    private fun record(contractId: UUID, amount: String) = SaleRecord(
        contractId = contractId,
        sellerId = sellerId,
        signedAt = OffsetDateTime.parse("2026-11-02T09:00:00+09:00"),
        monthlyAmount = BigDecimal(amount),
        district = DistrictCode(sidoCode = "11", sigunguCode = "110"),
        free = false,
    )

    @Test
    fun `음수 금액이면 그 계약 ID만 오류 로그에 남기고 금액은 남기지 않는다`() {
        assertOnlyInvalidIdLogged(listOf(record(validId, "98765"), record(invalidId, "-87654")))
    }

    @Test
    fun `중복 계약이면 그 계약 ID만 오류 로그에 남기고 금액은 남기지 않는다`() {
        assertOnlyInvalidIdLogged(listOf(record(validId, "98765"), record(invalidId, "87654"), record(invalidId, "87654")))
    }

    private fun assertOnlyInvalidIdLogged(records: List<SaleRecord>) {
        val logs = LogCapture.of(MonthlySales::class) {
            assertThrows<ServiceException> { MonthlySales.group(records, emptySet()) }
        }

        val log = logs.single()
        assertThat(log.level).isEqualTo(Level.ERROR)
        assertThat(log.message).contains(invalidId.toString()).doesNotContain(validId.toString(), "98765", "87654")
    }
}
