package com.media.bus.reservation.contract.service

import com.media.bus.reservation.contract.entity.enums.PaymentStatus
import com.media.bus.reservation.support.BookingTestEnv
import com.media.bus.reservation.support.ValueChange
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.junit.jupiter.api.Timeout
import java.math.BigDecimal
import java.time.OffsetDateTime
import java.util.*

/** 납부 변경이 돌려주는 전후 값은 표기가 아니라 값이 달라졌을 때만 다르다 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@Timeout(60)
@DisplayName("납부 변경의 전후 값")
class ContractPaymentValueChangeSpecTest {

    private val env = BookingTestEnv.h2()
    private val start = OffsetDateTime.parse("2027-01-01T00:00:00+09:00")
    private val end = OffsetDateTime.parse("2027-02-01T00:00:00+09:00")

    @AfterAll
    fun tearDown() = env.close()

    private fun contract(): UUID = env.contracts.createContract(contractRequestOf(env.stop(), start, end)).id

    private fun pay(
        id: UUID,
        amount: String,
        paidAt: String,
    ): ValueChange = env.contracts.updateContractPaymentStatus(
        id,
        null,
        PaymentStatus.PAID,
        BigDecimal(amount),
        OffsetDateTime.parse(paidAt),
    )

    /** 처음 납부한 뒤 [amount]와 [paidAt]으로 다시 저장한 전후 값 */
    private fun payAgain(amount: String, paidAt: String): ValueChange =
        contract().let { id ->
            pay(id, AMOUNT, PAID_AT)
            pay(id, amount, paidAt)
        }

    @Test
    fun `같은 금액을 다른 자릿수로 다시 저장하면 전후 값이 같다`() {
        listOf("100000", "100000.0", "100000.00").forEach { amount ->
            val change = payAgain(amount, PAID_AT)

            assertThat(change.after).describedAs(amount).isEqualTo(change.before)
            assertThat(change.after["paidAmount"]).isNotNull()
        }
    }

    @Test
    fun `같은 순간을 다른 시간대 표기로 다시 저장하면 전후 값이 같다`() {
        listOf("2027-01-05T10:00:00+09:00", "2027-01-05T01:00:00Z", "2027-01-04T20:00:00-05:00").forEach { paidAt ->
            val change = payAgain(AMOUNT, paidAt)

            assertThat(change.after).describedAs(paidAt).isEqualTo(change.before)
            assertThat(change.after["paidAt"]).isNotNull()
        }
    }

    @Test
    fun `금액과 일시의 표기가 함께 달라도 값이 같으면 전후 값이 같다`() {
        val id = contract()
        pay(id, "100000.00", "2027-01-05T01:00:00Z")

        val change = pay(id, "100000", "2027-01-05T10:00:00+09:00")

        assertThat(change.after).isEqualTo(change.before)
    }

    @Test
    fun `금액이 다르면 납부 금액의 전후 값만 다르다`() {
        val change = payAgain("100000.01", PAID_AT)

        assertThat(change.after["paidAmount"]).isNotEqualTo(change.before["paidAmount"])
        assertThat(change.after - "paidAmount").isEqualTo(change.before - "paidAmount")
    }

    @Test
    fun `시각 글자가 같아도 다른 순간이면 납부 일시의 전후 값만 다르다`() {
        listOf("2027-01-05T10:00:00Z", "2027-01-05T10:00:01+09:00").forEach { paidAt ->
            val change = payAgain(AMOUNT, paidAt)

            assertThat(change.after["paidAt"]).describedAs(paidAt).isNotEqualTo(change.before["paidAt"])
            assertThat(change.after - "paidAt").isEqualTo(change.before - "paidAt")
        }
    }

    private companion object {

        const val AMOUNT = "100000"

        const val PAID_AT = "2027-01-05T10:00:00+09:00"
    }
}
