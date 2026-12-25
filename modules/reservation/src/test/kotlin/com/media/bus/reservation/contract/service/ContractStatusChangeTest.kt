package com.media.bus.reservation.contract.service

import com.media.bus.common.exceptions.BusinessException
import com.media.bus.reservation.contract.entity.ContractTable
import com.media.bus.reservation.contract.entity.enums.ContractStatus
import com.media.bus.reservation.contract.entity.enums.PaymentStatus
import com.media.bus.reservation.contract.result.ContractResult
import com.media.bus.reservation.support.BookingTestEnv
import org.assertj.core.api.Assertions.assertThat
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.junit.jupiter.api.assertThrows
import java.math.BigDecimal
import java.time.OffsetDateTime
import java.util.*

/** 관리자가 바꾸는 계약 상태와 납부. 행 잠금은 ContractRowLockPostgresIT가 본다 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@DisplayName("계약 상태와 납부 변경")
class ContractStatusChangeTest {

    private data class Cancellation(
        val status: ContractStatus,
        val cancelledAt: OffsetDateTime?,
        val reason: String?,
    )

    private val env = BookingTestEnv.h2()
    private val start = OffsetDateTime.parse("2027-01-01T00:00:00+09:00")
    private val end = OffsetDateTime.parse("2027-02-01T00:00:00+09:00")

    @AfterAll
    fun tearDown() = env.close()

    @Test
    fun `대기 계약을 활성으로 바꾸면 전후 상태를 돌려주고 취소 칸은 비어 있다`() {
        val id = pendingContract()

        val change = env.contracts.updateContractStatus(id, null, ContractStatus.ACTIVE, null)

        assertThat(change.before).isEqualTo(mapOf("status" to "PENDING"))
        assertThat(change.after).isEqualTo(mapOf("status" to "ACTIVE"))
        assertThat(cancellationOf(id)).isEqualTo(Cancellation(ContractStatus.ACTIVE, null, null))
    }

    @Test
    fun `취소하면 취소 일시와 사유를 남기고 다시 취소해도 처음 값이 그대로다`() {
        val id = pendingContract()

        env.contracts.updateContractStatus(id, null, ContractStatus.CANCELLED, "고객 요청")
        val cancelled = cancellationOf(id)
        val again = env.contracts.updateContractStatus(id, null, ContractStatus.CANCELLED, "다른 사유")

        assertThat(cancelled.status).isEqualTo(ContractStatus.CANCELLED)
        assertThat(cancelled.cancelledAt).isNotNull()
        assertThat(cancelled.reason).isEqualTo("고객 요청")
        assertThat(again.before).isEqualTo(again.after)
        assertThat(cancellationOf(id)).isEqualTo(cancelled)
    }

    @Test
    fun `바꿀 수 없는 상태면 C0010이고 저장된 값은 그대로다`() {
        val pending = pendingContract()
        val cancelled = pendingContract().also { env.contracts.updateContractStatus(it, null, ContractStatus.CANCELLED, "고객 요청") }
        val before = listOf(pending, cancelled).map(::cancellationOf)

        val expirePending = assertThrows<BusinessException> {
            env.contracts.updateContractStatus(pending, null, ContractStatus.EXPIRED, null)
        }
        val reviveCancelled = assertThrows<BusinessException> {
            env.contracts.updateContractStatus(cancelled, null, ContractStatus.ACTIVE, null)
        }

        assertThat(listOf(expirePending.result, reviveCancelled.result)).containsOnly(ContractResult.CONTRACT_INVALID_STATE_TRANSITION)
        assertThat(listOf(pending, cancelled).map(::cancellationOf)).isEqualTo(before)
    }

    @Test
    fun `금액과 일시 없이 납부완료로 바꾸면 총액과 지금으로 채운다`() {
        val id = pendingContract()

        val change = env.contracts.updateContractPaymentStatus(id, null, PaymentStatus.PAID, null, null)

        val saved = env.contracts.getContractDetail(id)
        assertThat(saved.paymentStatus).isEqualTo(PaymentStatus.PAID)
        assertThat(saved.paidAmount).isEqualByComparingTo(BigDecimal("1000"))
        assertThat(saved.paidAt).isNotNull()
        assertThat(change.before).isEqualTo(mapOf("paymentStatus" to "UNPAID", "paidAmount" to null, "paidAt" to null))
        assertThat(change.after["paymentStatus"]).isEqualTo("PAID")
        assertThat(change.after["paidAmount"]).isEqualTo("1000.00")
        assertThat(change.after["paidAt"]).isNotNull()
    }

    @Test
    fun `이미 저장된 납부 금액과 일시는 비워서 다시 납부완료로 바꿔도 유지한다`() {
        val id = pendingContract()
        val paidAt = OffsetDateTime.parse("2027-01-05T10:00:00+09:00")

        env.contracts.updateContractPaymentStatus(id, null, PaymentStatus.PAID, BigDecimal("300.50"), paidAt)
        env.contracts.updateContractPaymentStatus(id, null, PaymentStatus.PAID, null, null)

        val saved = env.contracts.getContractDetail(id)
        assertThat(saved.paidAmount).isEqualByComparingTo(BigDecimal("300.50"))
        assertThat(saved.paidAt).isAtSameInstantAs(paidAt)
    }

    @Test
    fun `납부완료가 아닌 상태로 바꾸면 납부 금액과 일시를 지운다`() {
        val id = pendingContract()
        env.contracts.updateContractPaymentStatus(id, null, PaymentStatus.PAID, null, null)

        val change = env.contracts.updateContractPaymentStatus(id, null, PaymentStatus.OVERDUE, null, null)

        val saved = env.contracts.getContractDetail(id)
        assertThat(saved.paymentStatus).isEqualTo(PaymentStatus.OVERDUE)
        assertThat(listOf(saved.paidAmount, saved.paidAt)).containsOnlyNulls()
        assertThat(change.after).isEqualTo(mapOf("paymentStatus" to "OVERDUE", "paidAmount" to null, "paidAt" to null))
    }

    private fun pendingContract(): UUID = env.contracts.createContract(contractRequestOf(env.stop(), start, end)).id

    private fun cancellationOf(id: UUID): Cancellation = env.tx {
        ContractTable.selectAll().where { ContractTable.id eq id }.single().let {
            Cancellation(it[ContractTable.status], it[ContractTable.cancelledAt], it[ContractTable.cancelReason])
        }
    }
}
