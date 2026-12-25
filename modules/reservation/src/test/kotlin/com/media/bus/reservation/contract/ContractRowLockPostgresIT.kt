package com.media.bus.reservation.contract

import com.media.bus.common.exceptions.BusinessException
import com.media.bus.reservation.contract.entity.ContractTable
import com.media.bus.reservation.contract.entity.enums.ContractStatus
import com.media.bus.reservation.contract.entity.enums.PaymentStatus
import com.media.bus.reservation.contract.result.ContractResult
import com.media.bus.reservation.support.*
import org.assertj.core.api.Assertions.assertThat
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.junit.jupiter.api.Timeout
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable
import java.math.BigDecimal
import java.time.OffsetDateTime
import java.util.*

/** 같은 계약을 바꾸는 요청은 앞 요청이 끝나기를 기다렸다가 새 값을 보고 처리한다 (실제 PostgreSQL 필요, 기본 비활성) */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@EnabledIfEnvironmentVariable(named = "RESERVATION_IT_JDBC_URL", matches = ".+")
@Timeout(120)
@DisplayName("계약 상태와 납부 변경의 행 잠금")
class ContractRowLockPostgresIT {

    private data class Cancellation(
        val status: ContractStatus,
        val cancelled: Boolean,
        val reason: String?,
    )

    private lateinit var postgres: PostgresIt
    private lateinit var env: BookingTestEnv

    @BeforeAll
    fun setUp() {
        postgres = PostgresIt("reservation_it_contract_row_lock")
        env = BookingTestEnv(postgres.dataSource())
    }

    @AfterAll
    fun tearDown() {
        postgres.close()
        env.close()
    }

    @Test
    fun `취소가 끝나기를 기다린 활성화는 C0010이고 취소 일시가 남은 ACTIVE 계약이 생기지 않는다`() {
        val id = pendingContract()

        val activation = afterWaitingFor({ changeStatus(id, ContractStatus.CANCELLED, REASON) }) { changeStatus(id, ContractStatus.ACTIVE) }

        assertThat((activation.exceptionOrNull() as? BusinessException)?.result).isEqualTo(ContractResult.CONTRACT_INVALID_STATE_TRANSITION)
        assertThat(cancellationOf(id)).isEqualTo(Cancellation(ContractStatus.CANCELLED, true, REASON))
    }

    @Test
    fun `활성화가 끝나기를 기다린 취소는 ACTIVE에서 CANCELLED로 바꾼다`() {
        val id = pendingContract()

        val cancellation = afterWaitingFor({ changeStatus(id, ContractStatus.ACTIVE) }) { changeStatus(id, ContractStatus.CANCELLED, REASON) }

        assertThat(cancellation.getOrThrow().before).isEqualTo(mapOf("status" to "ACTIVE"))
        assertThat(cancellationOf(id)).isEqualTo(Cancellation(ContractStatus.CANCELLED, true, REASON))
    }

    @Test
    fun `납부 처리가 끝나기를 기다린 금액 없는 납부완료는 먼저 저장된 금액과 일시를 덮지 않는다`() {
        val id = pendingContract()
        val paidAmount = BigDecimal("300.50")
        val paidAt = OffsetDateTime.parse("2027-01-05T10:00:00+09:00")

        val payment = afterWaitingFor({ markPaid(id, paidAmount, paidAt) }) { markPaid(id, null, null) }

        val before = payment.getOrThrow().before
        val saved = env.contracts.getContractDetail(id)
        assertThat(before["paymentStatus"] to before["paidAmount"]).isEqualTo("PAID" to "300.50")
        assertThat(saved.paidAmount).isEqualByComparingTo(paidAmount)
        assertThat(saved.paidAt).isAtSameInstantAs(paidAt)
    }

    /** [first]가 트랜잭션을 끝내지 않은 동안 [second]를 시작하고, [second]가 DB 잠금을 기다리는 것을 확인한 뒤 [first]를 커밋한다 */
    private fun <T> afterWaitingFor(first: () -> Any, second: () -> T): Result<T> = env.tx {
        first()
        postgres.submit(second).also { postgres.awaitLockWaiters(1) }
    }.await()

    private fun pendingContract(): UUID =
        env.contracts.createContract(env.contractRequest(env.stop(), today().plusDays(1), today().plusDays(10))).id

    private fun changeStatus(
        id: UUID,
        status: ContractStatus,
        reason: String? = null,
    ) = env.contracts.updateContractStatus(id, null, status, reason)

    private fun markPaid(
        id: UUID,
        amount: BigDecimal?,
        at: OffsetDateTime?,
    ) = env.contracts.updateContractPaymentStatus(id, null, PaymentStatus.PAID, amount, at)

    private fun cancellationOf(id: UUID): Cancellation = env.tx {
        ContractTable.selectAll().where { ContractTable.id eq id }.single().let {
            Cancellation(it[ContractTable.status], it[ContractTable.cancelledAt] != null, it[ContractTable.cancelReason])
        }
    }

    private companion object {

        const val REASON = "고객 요청"
    }
}
