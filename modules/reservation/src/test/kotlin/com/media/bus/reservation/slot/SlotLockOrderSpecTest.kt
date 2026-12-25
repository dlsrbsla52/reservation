package com.media.bus.reservation.slot

import com.media.bus.reservation.contract.entity.enums.ExistingSaleOutcome
import com.media.bus.reservation.reservation.dto.response.StopInfo
import com.media.bus.reservation.support.*
import org.assertj.core.api.Assertions.assertThat
import org.jetbrains.exposed.v1.core.Transaction
import org.jetbrains.exposed.v1.core.statements.StatementContext
import org.jetbrains.exposed.v1.core.statements.StatementInterceptor
import org.jetbrains.exposed.v1.core.statements.expandArgs
import org.jetbrains.exposed.v1.jdbc.transactions.TransactionManager
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance

/** 정류장을 차지하는 네 경로는 그 정류장의 계약이나 예약을 읽기 전에 정류장 잠금 행을 잠근다. 실제로 실행한 SQL의 순서로 본다 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@DisplayName("정류장 잠금과 점유 조회의 순서")
class SlotLockOrderSpecTest {

    private val env = BookingTestEnv.h2()

    @AfterAll
    fun tearDown() = env.close()

    @Test
    fun `회원 예약은 정류장을 잠근 뒤에 계약과 예약을 읽는다`() {
        val stop = env.stop()

        val statements = statementsOn(stop) { assertThat(env.reserve(stop, today().plusDays(30)).errorCode).isNull() }

        assertLockedBeforeReading(statements, stop, CONTRACT, RESERVATION)
    }

    @Test
    fun `파트너 신청은 정류장을 잠근 뒤에 계약과 예약을 읽는다`() {
        val stop = env.stop()

        val statements = statementsOn(stop) { assertThat(env.applyPartner(stop, today().plusDays(30)).errorCode).isNull() }

        assertLockedBeforeReading(statements, stop, CONTRACT, RESERVATION)
    }

    @Test
    fun `계약 등록은 정류장을 잠근 뒤에 겹치는 계약을 읽는다`() {
        val stop = env.stop()

        val statements = statementsOn(stop) {
            env.contracts.createContract(env.contractRequest(stop, today().plusDays(1), today().plusDays(10)))
        }

        assertLockedBeforeReading(statements, stop, CONTRACT)
    }

    @Test
    fun `기존 판매분 넣기는 정류장을 잠근 뒤에 계약과 예약을 읽는다`() {
        val stop = env.stop()

        val statements = statementsOn(stop) {
            val result = env.existingSales.importAll(listOf(env.row(stop, today().plusDays(30)))).single()
            assertThat(result.outcome).isEqualTo(ExistingSaleOutcome.CREATED)
        }

        assertLockedBeforeReading(statements, stop, CONTRACT, RESERVATION)
    }

    /** [request]가 이 정류장을 두고 실행한 SQL을 순서대로 돌려준다. 회원·거래처 한도 조회에는 정류장이 없어 빠지고, 잠금 행을 미리 만드는 SQL도 뺀다 */
    private fun statementsOn(stop: StopInfo, request: () -> Unit): List<String> {
        val statements = mutableListOf<String>()
        env.tx {
            TransactionManager.current().registerInterceptor(
                object : StatementInterceptor {
                    override fun beforeExecution(transaction: Transaction, context: StatementContext) {
                        statements += context.expandArgs(transaction).lowercase().replace("\"", "")
                    }
                },
            )
            request()
        }

        return statements.filter { stop.id.toString() in it }.filterNot { LOCK_TABLE in it && FOR_UPDATE !in it }
    }

    /** 정류장을 두고 실행한 첫 SQL이 그 정류장의 잠금이고, [tables]는 그 뒤에 읽었는지 본다 */
    private fun assertLockedBeforeReading(
        statements: List<String>,
        stop: StopInfo,
        vararg tables: String,
    ) {
        assertThat(statements).isNotEmpty()
        assertThat(statements.first()).contains(LOCK_TABLE, "'${slotKey(stop)}'", FOR_UPDATE)
        assertThat(tables.filter { table -> statements.drop(1).any { "from $table where" in it } }).containsExactly(*tables)
    }

    private companion object {

        const val LOCK_TABLE = "reservation.booking_lock"
        const val CONTRACT = "reservation.contract"
        const val RESERVATION = "reservation.reservation"
        const val FOR_UPDATE = "for update"
    }
}
