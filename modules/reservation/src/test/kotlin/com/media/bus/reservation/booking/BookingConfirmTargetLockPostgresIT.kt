package com.media.bus.reservation.booking

import com.media.bus.reservation.contracttarget.entity.enums.ContractTargetStatus
import com.media.bus.reservation.reservation.entity.enums.ReservationStatus
import com.media.bus.reservation.reservation.result.ReservationResult
import com.media.bus.reservation.support.*
import com.media.bus.reservation.support.InMemoryHoldGate.Mode
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.*
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable
import java.sql.Connection
import java.util.*

/** 확정과 확정 정보 수정이 계약 대상의 사용 중지와 겹치면 그 트랜잭션이 끝날 때까지 기다려 사용 중지된 대상으로 그룹을 만들지 않는지 (실제 PostgreSQL 필요, 기본 비활성) */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@EnabledIfEnvironmentVariable(named = "RESERVATION_IT_JDBC_URL", matches = ".+")
@Timeout(180)
@DisplayName("확정과 계약 대상 사용 중지 PostgreSQL 검증")
class BookingConfirmTargetLockPostgresIT {

    private val admin = UUID.randomUUID()
    private val start = today().plusDays(30)
    private val end = start.plusDays(9)

    private lateinit var postgres: PostgresIt
    private lateinit var env: BookingTestEnv

    @BeforeAll
    fun setUp() {
        postgres = PostgresIt("reservation_it_target_lock")
        env = BookingTestEnv(postgres.dataSource())
    }

    @BeforeEach
    fun skipRedis() {
        env.redis.mode = Mode.DOWN
    }

    @AfterAll
    fun tearDown() {
        postgres.close()
        env.close()
    }

    @Test
    fun `확정은 계약 대상을 사용 중지하는 트랜잭션을 기다리고 상대가 커밋하면 R0019로 끝나며 그룹과 줄과 상태와 이력을 쓰지 않는다`() {
        val company = UUID.randomUUID()
        val id = env.bookApproved(company, env.stop())
        val target = env.contractTarget()
        val command = env.confirmOf(id, start = start, end = end, targetId = target)

        val result = env.unchangedAfter(id) { whileTargetIsDeactivating(target, commit = true) { env.bookings.confirm(admin, command) } }

        assertThat(sqlStateOf(result.exceptionOrNull())).isNotEqualTo(SQLSTATE_DEADLOCK)
        assertRejected(ReservationResult.CONTRACT_TARGET_INACTIVE) { result.getOrThrow() }
        assertThat(env.groupsOf(company)).isEmpty()
        assertThat(env.itemsOf(id)).isEmpty()
    }

    @Test
    fun `확정은 계약 대상을 사용 중지하는 트랜잭션을 기다리고 상대가 롤백하면 그 대상으로 확정된다`() {
        val company = UUID.randomUUID()
        val id = env.bookApproved(company, env.stop())
        val target = env.contractTarget()
        val command = env.confirmOf(id, start = start, end = end, targetId = target)

        val result = whileTargetIsDeactivating(target, commit = false) { env.bookings.confirm(admin, command) }

        assertThat(sqlStateOf(result.exceptionOrNull())).isNotEqualTo(SQLSTATE_DEADLOCK)
        val groupId = result.getOrThrow().confirmedGroupId()
        assertThat(env.savedGroup(groupId).contractTargetId).isEqualTo(target)
        assertThat(env.saved(id).status).isEqualTo(ReservationStatus.CONFIRMED)
        assertThat(env.confirmGroupIdOf(id)).isEqualTo(groupId)
    }

    @Test
    fun `확정 정보 수정이 대상을 바꿀 때 새 대상을 사용 중지하는 트랜잭션을 기다리고 상대가 커밋하면 R0019로 끝나며 아무것도 쓰지 않는다`() {
        val company = UUID.randomUUID()
        val id = env.bookApproved(company, env.stop())
        val firstGroup = env.confirmAll(id, start = start, end = end)
        val other = env.contractTarget()
        val update = updateOf(id, start = start.plusDays(1), end = end.plusDays(1), targetId = other)

        val result = env.unchangedAfter(id) { whileTargetIsDeactivating(other, commit = true) { env.bookings.updateConfirm(admin, update) } }

        assertThat(sqlStateOf(result.exceptionOrNull())).isNotEqualTo(SQLSTATE_DEADLOCK)
        assertRejected(ReservationResult.CONTRACT_TARGET_INACTIVE) { result.getOrThrow() }
        assertThat(env.groupsOf(company).map { it.id }).containsExactly(firstGroup)
        assertThat(env.confirmGroupIdOf(id)).isEqualTo(firstGroup)
    }

    @Test
    fun `확정 정보 수정이 대상을 바꿀 때 새 대상을 사용 중지하는 트랜잭션을 기다리고 상대가 롤백하면 새 대상으로 고쳐진다`() {
        val company = UUID.randomUUID()
        val id = env.bookApproved(company, env.stop())
        val firstGroup = env.confirmAll(id, start = start, end = end)
        val other = env.contractTarget()
        val update = updateOf(id, start = start.plusDays(1), end = end.plusDays(1), targetId = other)

        val result = whileTargetIsDeactivating(other, commit = false) { env.bookings.updateConfirm(admin, update) }

        assertThat(sqlStateOf(result.exceptionOrNull())).isNotEqualTo(SQLSTATE_DEADLOCK)
        val newGroup = result.getOrThrow().updated().groupId
        assertThat(newGroup).isNotEqualTo(firstGroup)
        assertThat(env.savedGroup(newGroup).contractTargetId).isEqualTo(other)
        assertThat(env.confirmGroupIdOf(id)).isEqualTo(newGroup)
    }

    /** 다른 트랜잭션이 계약 대상을 사용 중지로 바꾸고 커밋 전에 행 잠금을 쥔 동안 [task]를 시작한다. [task]가 그 트랜잭션을 기다리는 것을 확인한 뒤 커밋하거나 롤백하고 [task]의 결과를 돌려준다 */
    private fun <T> whileTargetIsDeactivating(
        targetId: UUID,
        commit: Boolean,
        task: () -> T,
    ): Result<T> = postgres.monitor.connection.use { connection ->
        connection.autoCommit = false

        try {
            val pid = backendPid(connection)
            val changed = connection.prepareStatement("UPDATE reservation.contract_target SET status = ? WHERE id = ?").use { statement ->
                statement.setString(1, ContractTargetStatus.INACTIVE.name)
                statement.setObject(2, targetId)
                statement.executeUpdate()
            }
            assertThat(changed).isEqualTo(1)
            val future = postgres.submit(task)
            awaitUntil("계약 대상 행 잠금을 기다리는 작업") { future.isDone || isWaitingOn(pid) }
            assertThat(future.isDone).describedAs("계약 대상을 고치는 트랜잭션이 끝나기 전에 작업이 끝났다").isFalse()

            if (commit) connection.commit() else connection.rollback()

            future.await()
        } finally {
            connection.rollback()
        }
    }

    /** 이 테스트의 서비스 연결 중 [pid]가 쥔 잠금을 기다리는 것이 있는지 pg_stat_activity와 pg_locks로 본다 */
    private fun isWaitingOn(pid: Int): Boolean = postgres.monitor.connection.use { connection ->
        connection.prepareStatement(WAITING_ON).use { statement ->
            statement.setString(1, postgres.connectionName)
            statement.setInt(2, pid)
            statement.executeQuery().use { it.next() && it.getInt(1) > 0 }
        }
    }

    private fun backendPid(connection: Connection): Int =
        connection.prepareStatement("SELECT pg_backend_pid()").use { statement ->
            statement.executeQuery().use { result ->
                result.next()
                result.getInt(1)
            }
        }

    private companion object {

        const val WAITING_ON = "SELECT count(DISTINCT a.pid) FROM pg_stat_activity a " +
            "JOIN pg_locks l ON l.pid = a.pid AND NOT l.granted " +
            "WHERE a.application_name = ? AND a.wait_event_type = 'Lock' AND ? = ANY(pg_blocking_pids(a.pid))"
    }
}
