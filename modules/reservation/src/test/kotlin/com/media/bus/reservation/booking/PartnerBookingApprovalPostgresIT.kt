package com.media.bus.reservation.booking

import com.media.bus.reservation.booking.dto.ApprovalResult
import com.media.bus.reservation.booking.dto.ApprovalUpdateResult
import com.media.bus.reservation.booking.dto.PartnerBookingItem
import com.media.bus.reservation.booking.entity.enums.BookingAction
import com.media.bus.reservation.booking.lock.BookingLockKey
import com.media.bus.reservation.contract.dto.request.CreateContractRequest
import com.media.bus.reservation.contract.dto.response.ContractResponse
import com.media.bus.reservation.contract.entity.enums.PaymentCycle
import com.media.bus.reservation.contract.entity.enums.PaymentMethod
import com.media.bus.reservation.reservation.dto.response.StopInfo
import com.media.bus.reservation.reservation.entity.ReservationTable
import com.media.bus.reservation.reservation.entity.enums.BookingChannel
import com.media.bus.reservation.reservation.entity.enums.ReservationStatus
import com.media.bus.reservation.reservation.result.ReservationResult
import com.media.bus.reservation.slot.StopSlot
import com.media.bus.reservation.support.*
import com.media.bus.reservation.support.InMemoryHoldGate.Mode
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.catchThrowable
import org.awaitility.Awaitility.await
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.update
import org.junit.jupiter.api.*
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable
import org.springframework.jdbc.datasource.DriverManagerDataSource
import java.math.BigDecimal
import java.sql.SQLException
import java.time.Duration
import java.time.LocalDate
import java.time.OffsetDateTime
import java.util.*
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit

/** 전체 승인과 승인 정보 수정이 다른 쓰기와 겹칠 때 교착(40P01) 없이 하나만 반영되는지와 V009 제약 (실제 PostgreSQL 필요, 기본 비활성) */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@EnabledIfEnvironmentVariable(named = "RESERVATION_IT_JDBC_URL", matches = ".+")
@Timeout(180)
@DisplayName("파트너 부킹 승인 PostgreSQL 검증")
class PartnerBookingApprovalPostgresIT {

    private val connectionName = "approval-it-${UUID.randomUUID().toString().take(8)}"

    private val pool = Executors.newCachedThreadPool()
    private val admin = UUID.randomUUID()
    private val start = today().plusDays(30)
    private val end = start.plusDays(9)

    private lateinit var monitor: DriverManagerDataSource
    private lateinit var env: BookingTestEnv

    @BeforeAll
    fun setUp() {
        monitor = dataSource("$connectionName-monitor")
        BookingTestEnv.migratePostgres(monitor)
        env = BookingTestEnv(dataSource(connectionName))
    }

    @BeforeEach
    fun skipRedis() {
        env.redis.mode = Mode.DOWN
    }

    @AfterAll
    fun tearDown() {
        pool.shutdownNow()
        env.close()
    }

    private fun dataSource(applicationName: String) = DriverManagerDataSource(
        System.getenv("RESERVATION_IT_JDBC_URL"),
        System.getenv("RESERVATION_IT_DB_USER") ?: "postgres",
        System.getenv("RESERVATION_IT_DB_PASSWORD") ?: "it",
    ).apply { connectionProperties = Properties().apply { setProperty("ApplicationName", applicationName) } }

    private fun slotKey(stop: StopInfo): String = BookingLockKey.slot(stop.id, StopSlot.DEFAULT_NO)

    private fun <T> submit(task: () -> T): Future<Result<T>> = pool.submit(Callable { runCatching(task) })

    private fun <T> Future<Result<T>>.await(): Result<T> = get(40, TimeUnit.SECONDS)

    /** 예외의 원인을 따라가 처음 만난 SQLSTATE */
    private fun sqlStateOf(error: Throwable?): String? =
        generateSequence(error) { it.cause }.filterIsInstance<SQLException>().firstOrNull()?.sqlState

    /** 모든 작업이 예외 없이, 특히 교착(40P01) 없이 끝났는지 확인하고 값을 돌려준다 */
    private fun <T> List<Result<T>>.values(): List<T> {
        val errors = mapNotNull { it.exceptionOrNull() }
        assertThat(errors.map { sqlStateOf(it) }).doesNotContain(SQLSTATE_DEADLOCK)
        assertThat(errors).isEmpty()

        return map { it.getOrThrow() }
    }

    /** DB 잠금을 기다리는 연결이 [count]개가 될 때까지 기다린다 */
    private fun awaitLockWaiters(count: Int) {
        await("DB 잠금을 기다리는 연결 ${count}개").atMost(Duration.ofSeconds(10)).pollInterval(Duration.ofMillis(20)).until {
            monitor.connection.use { connection ->
                connection.prepareStatement(
                    "SELECT count(*) FROM pg_stat_activity WHERE application_name = ? AND wait_event_type = 'Lock'",
                ).use { statement ->
                    statement.setString(1, connectionName)
                    statement.executeQuery().use { it.next() && it.getInt(1) >= count }
                }
            }
        }
    }

    /** 정류장 잠금을 쥔 채 작업을 차례로 줄 세우고, 모두 기다리기 시작하면 놓는다. 먼저 넘긴 작업이 먼저 잠금을 얻는다 */
    private fun queueOnSlot(stop: StopInfo, vararg tasks: () -> Any): List<Result<Any>> {
        env.lockPreparer.prepare(slotKey(stop))
        val futures = env.tx {
            env.locks.lock(slotKey(stop))
            tasks.mapIndexed { index, task -> submit(task).also { awaitLockWaiters(index + 1) } }
        }

        return futures.map { it.await() }
    }

    /** 부킹 행을 [status]로 바꾸는 다른 트랜잭션이 커밋되기 전에 [task]를 시작해 그 결과를 돌려준다 */
    private fun <T> whileRowIsChanging(
        id: UUID,
        status: ReservationStatus,
        task: () -> T,
    ): Result<T> = env.tx {
        ReservationTable.update({ ReservationTable.id eq id }) { it[ReservationTable.status] = status }
        submit(task).also { awaitLockWaiters(1) }
    }.await()

    private fun contractRequest(stop: StopInfo) = CreateContractRequest(
        stopId = stop.id,
        contractName = "테스트 계약",
        totalAmount = BigDecimal("1000"),
        payAmount = null,
        paymentCycle = PaymentCycle.MONTHLY,
        paymentMethod = PaymentMethod.BANK_TRANSFER,
        memberId = null,
        note = null,
        contractStartDate = start.kst(),
        contractEndDate = start.plusDays(10).kst(),
    )

    @Test
    fun `같은 정류장들을 반대 순서로 승인하는 두 요청이 동시에 오면 한쪽만 승인되고 다른 쪽은 모두 R0006이다`() {
        repeat(10) {
            val company = UUID.randomUUID()
            val ids = List(3) { env.book(company, env.stop()) }
            val forward = env.approvalOf(*ids.toTypedArray(), start = start, end = end)
            val backward = env.approvalOf(*ids.reversed().toTypedArray(), start = start.plusDays(1), end = end)

            val results = race(listOf({ env.bookings.approve(admin, forward) }, { env.bookings.approve(admin, backward) })).values()

            assertThat(results.count { it is ApprovalResult.Approved }).isEqualTo(1)
            val winner = results.indexOfFirst { it is ApprovalResult.Approved }
            val loserIds = if (winner == 0) ids.reversed() else ids
            assertThat(results[1 - winner].failedCodes())
                .containsExactlyElementsOf(loserIds.map { it to ReservationResult.RESERVATION_INVALID_STATE_TRANSITION.code })
            assertThat(ids.map { env.approvalGroupIdOf(it) }).containsOnly(results[winner].approvedGroupId())
            assertThat(env.groupsOf(company)).hasSize(1)
        }
    }

    @Test
    fun `두 정류장이 겹치는 두 승인이 반대 순서로 동시에 오면 진 쪽은 겹친 부킹만 R0006이고 제 부킹은 그대로다`() {
        repeat(10) {
            val company = UUID.randomUUID()
            val (onlyFirst, shared1, shared2, onlySecond) = List(4) { env.book(company, env.stop()) }
            val first = env.approvalOf(onlyFirst, shared1, shared2, start = start, end = end)
            val second = env.approvalOf(shared2, shared1, onlySecond, start = start, end = end)

            val results = race(listOf({ env.bookings.approve(admin, first) }, { env.bookings.approve(admin, second) })).values()

            assertThat(results.count { it is ApprovalResult.Approved }).isEqualTo(1)
            val firstWon = results[0] is ApprovalResult.Approved
            val loser = if (firstWon) results[1] else results[0]
            val loserOwn = if (firstWon) onlySecond else onlyFirst
            val loserShared = if (firstWon) listOf(shared2, shared1) else listOf(shared1, shared2)
            assertThat(loser.failedCodes()).containsExactlyElementsOf(
                loserShared.map {
                    it to
                        ReservationResult.RESERVATION_INVALID_STATE_TRANSITION.code
                },
            )
            assertThat(env.saved(loserOwn).status).isEqualTo(ReservationStatus.PENDING)
            assertThat(env.approvalGroupIdOf(loserOwn)).isNull()
            assertThat(env.groupsOf(company)).hasSize(1)
        }
    }

    @Test
    fun `계약 등록이 먼저 커밋되면 승인은 그 계약을 돌려주고 아무것도 저장하지 않는다`() {
        val company = UUID.randomUUID()
        val stop = env.stop()
        val id = env.book(company, stop)
        val command = env.approvalOf(id, start = start, end = end)

        val (created, approved) = queueOnSlot(
            stop,
            { env.contracts.createContract(contractRequest(stop)) },
            { env.bookings.approve(admin, command) },
        )

        val contractId = (created.getOrThrow() as ContractResponse).id
        val failure = (approved.getOrThrow() as ApprovalResult).failures().single()
        assertThat(failure.errorCode).isEqualTo(ReservationResult.STOP_UNDER_CONTRACT.code)
        assertThat(failure.conflicts.map { it.contractId }).containsExactly(contractId)
        assertThat(env.saved(id).status).isEqualTo(ReservationStatus.PENDING)
        assertThat(env.groupsOf(company)).isEmpty()
    }

    @Test
    fun `승인이 먼저 커밋되면 겹치는 계약도 저장된다`() {
        val company = UUID.randomUUID()
        val stop = env.stop()
        val id = env.book(company, stop)
        val command = env.approvalOf(id, start = start, end = end)

        val (approved, created) = queueOnSlot(
            stop,
            { env.bookings.approve(admin, command) },
            { env.contracts.createContract(contractRequest(stop)) },
        )

        (approved.getOrThrow() as ApprovalResult).approvedGroupId()
        assertThat(created.exceptionOrNull()).isNull()
        assertThat(env.contractCountOn(stop)).isEqualTo(1)
        assertThat(env.saved(id).status).isEqualTo(ReservationStatus.APPROVED)
    }

    @Test
    fun `파트너 취소가 먼저 커밋되면 승인 전체가 R0006이고 그룹이 없다`() {
        val company = UUID.randomUUID()
        val (cancelled, other) = List(2) { env.book(company, env.stop()) }
        val command = env.approvalOf(cancelled, other, start = start, end = end)

        val approved = whileRowIsChanging(cancelled, ReservationStatus.CANCELLED) { env.bookings.approve(admin, command) }

        assertThat(approved.getOrThrow().failedCodes()).containsExactly(cancelled to ReservationResult.RESERVATION_INVALID_STATE_TRANSITION.code)
        assertThat(env.saved(other).status).isEqualTo(ReservationStatus.PENDING)
        assertThat(env.approvalGroupIdOf(other)).isNull()
        assertThat(env.groupsOf(company)).isEmpty()
    }

    @Test
    fun `승인과 파트너 취소가 동시에 오면 하나만 반영되고 취소가 이기면 승인 전체가 R0006이다`() {
        repeat(10) {
            val company = UUID.randomUUID()
            val (target, other) = List(2) { env.book(company, env.stop()) }
            val command = env.approvalOf(target, other, start = start, end = end)

            val (approved, cancelled) = race(
                listOf<() -> Any>(
                    { env.bookings.approve(admin, command) },
                    { env.bookings.cancel(company, UUID.randomUUID(), target) },
                ),
            )

            assertThat(sqlStateOf(approved.exceptionOrNull())).isNotEqualTo(SQLSTATE_DEADLOCK)
            val result = approved.getOrThrow() as ApprovalResult

            if (result is ApprovalResult.Approved) {
                assertRejected(ReservationResult.RESERVATION_NOT_CANCELLABLE) { cancelled.getOrThrow() }
                assertThat(listOf(target, other).map { env.saved(it).status }).containsOnly(ReservationStatus.APPROVED)
                assertThat(env.groupsOf(company)).hasSize(1)
            } else {
                assertThat(cancelled.exceptionOrNull()).isNull()
                assertThat(result.failedCodes()).containsExactly(target to ReservationResult.RESERVATION_INVALID_STATE_TRANSITION.code)
                assertThat(
                    listOf(target, other).map {
                        env.saved(it).status
                    },
                ).containsExactly(ReservationStatus.CANCELLED, ReservationStatus.PENDING)
                assertThat(env.groupsOf(company)).isEmpty()
            }
        }
    }

    @Test
    fun `승인과 만료 정리가 겹치면 하나만 반영되고 만료가 이기면 승인 전체가 R0006이다`() {
        repeat(10) {
            val company = UUID.randomUUID()
            val overdue = env.book(company, env.stop()).also { env.passHold(it) }
            val live = env.book(company, env.stop())
            val command = env.approvalOf(overdue, live, start = start, end = end)

            val (approved, swept) = race(
                listOf<() -> Any>(
                    { env.bookings.approve(admin, command) },
                    { env.reservations.expireOverdueHolds() },
                ),
            )

            assertThat(swept.exceptionOrNull()).isNull()
            val result = approved.getOrThrow() as ApprovalResult

            if (result is ApprovalResult.Approved) {
                assertThat(listOf(overdue, live).map { env.saved(it).status }).containsOnly(ReservationStatus.APPROVED)
                assertThat(env.historyOf(overdue).map { it.action }).containsExactly(BookingAction.REQUESTED, BookingAction.APPROVED)
            } else {
                assertThat(result.failedCodes()).containsExactly(overdue to ReservationResult.RESERVATION_INVALID_STATE_TRANSITION.code)
                assertThat(
                    listOf(overdue, live).map {
                        env.saved(it).status
                    },
                ).containsExactly(ReservationStatus.EXPIRED, ReservationStatus.PENDING)
                assertThat(env.historyOf(overdue).map { it.action }).containsExactly(BookingAction.REQUESTED, BookingAction.EXPIRED)
                assertThat(env.groupsOf(company)).isEmpty()
            }
        }
    }

    @Test
    fun `승인과 다른 회사의 넘겨받기가 겹치면 하나만 반영된다`() {
        repeat(10) {
            val stop = env.stop()
            val overdue = env.book(UUID.randomUUID(), stop).also { env.passHold(it) }
            val command = env.approvalOf(overdue, start = start, end = end)

            val (approved, applied) = race(
                listOf<() -> Any>(
                    { env.bookings.approve(admin, command) },
                    { env.applyOne(UUID.randomUUID(), stop) },
                ),
            )

            val result = approved.getOrThrow() as ApprovalResult
            val item = applied.getOrThrow() as PartnerBookingItem

            if (result is ApprovalResult.Approved) {
                item.assertFailed(ReservationResult.STOP_ALREADY_BOOKED)
                assertThat(env.savedOn(stop).map { it.id to it.status }).containsExactly(overdue to ReservationStatus.APPROVED)
            } else {
                item.assertBooked()
                assertThat(result.failedCodes()).containsExactly(overdue to ReservationResult.RESERVATION_INVALID_STATE_TRANSITION.code)
                assertThat(env.savedOn(stop).associate { it.id to it.status })
                    .isEqualTo(mapOf(overdue to ReservationStatus.EXPIRED, item.bookingId to ReservationStatus.PENDING))
            }
        }
    }

    @Test
    fun `같은 부킹의 승인 정보 수정 둘이 겹쳐도 둘 다 반영되고 마지막 그룹이 앞 그룹을 가리킨다`() {
        repeat(5) {
            val id = env.book(UUID.randomUUID(), env.stop())
            val firstGroup = env.approveAll(id, start = start, end = end)
            val updates = listOf(1L, 2L).map { days ->
                updateOf(id, start = start.plusDays(days), end = end.plusDays(days), targetId = env.contractTarget())
            }

            val results = race(updates.map { command -> { env.bookings.updateApproval(admin, command) } }).values()

            val groups = results.map { it.updated().groupId }
            val last = env.approvalGroupIdOf(id)
            assertThat(groups).contains(last)
            val earlier = groups.single { it != last }
            assertThat(env.savedGroup(checkNotNull(last)).previousGroupId).isEqualTo(earlier)
            assertThat(env.savedGroup(earlier).previousGroupId).isEqualTo(firstGroup)
            val lastResult = results[groups.indexOf(last)] as ApprovalUpdateResult.Updated
            assertThat(lastResult.previousGroups.map { it.groupId }).containsOnly(earlier)
            assertThat(env.historyOf(id).map { it.action }).containsExactly(
                BookingAction.REQUESTED,
                BookingAction.APPROVED,
                BookingAction.APPROVAL_UPDATED,
                BookingAction.APPROVAL_UPDATED,
            )
        }
    }

    /** [sql]을 트랜잭션 하나에서 실행하고 되돌린다. 실패하면 SQLSTATE를, 성공하면 null을 돌려준다 */
    private fun stateOf(sql: String, vararg params: Any?): String? = monitor.connection.use { connection ->
        connection.autoCommit = false

        try {
            connection.prepareStatement(sql).use { statement ->
                params.forEachIndexed { index, value -> statement.setObject(index + 1, value) }
                statement.executeUpdate()
            }
            null
        } catch (e: SQLException) {
            e.sqlState
        } finally {
            connection.rollback()
        }
    }

    /** 계약 대상과 승인 그룹을 바로 넣고 그룹 ID를 돌려준다 */
    private fun insertGroup(agencyId: UUID): UUID {
        val targetId = env.contractTarget()
        val groupId = UUID.randomUUID()
        val inserted = monitor.connection.use { connection ->
            connection.prepareStatement(GROUP_INSERT).use { statement ->
                listOf(groupId, agencyId, targetId, start, end, admin, OffsetDateTime.now(KST))
                    .forEachIndexed { index, value -> statement.setObject(index + 1, value) }
                statement.executeUpdate()
            }
        }
        assertThat(inserted).isEqualTo(1)

        return groupId
    }

    private fun insertReservation(
        status: ReservationStatus,
        agencyId: UUID,
        approvalGroupId: UUID?,
    ): String? {
        val now = OffsetDateTime.now(KST)

        return stateOf(
            "INSERT INTO reservation.reservation (id, member_id, stop_id, slot_no, status, hold_expires_at, consultation_requested_at, " +
                "desired_contract_start_date, channel, agency_id, approval_group_id) VALUES (?, ?, ?, 1, ?, ?, ?, ?, ?, ?, ?)",
            UUID.randomUUID(),
            UUID.randomUUID(),
            env.stop().id,
            status.name,
            null,
            now,
            start,
            BookingChannel.PARTNER.name,
            agencyId,
            approvalGroupId,
        )
    }

    @Test
    fun `그룹 없는 파트너 가부킹 완료는 CHECK가 막고 없는 그룹은 FK가 막는다`() {
        val company = UUID.randomUUID()
        val groupId = insertGroup(company)

        assertThat(insertReservation(ReservationStatus.APPROVED, company, null)).isEqualTo(SQLSTATE_CHECK)
        assertThat(insertReservation(ReservationStatus.APPROVED, company, UUID.randomUUID())).isEqualTo(SQLSTATE_FOREIGN_KEY)
        assertThat(insertReservation(ReservationStatus.APPROVED, company, groupId)).isNull()
        assertThat(insertReservation(ReservationStatus.REJECTED, company, groupId)).isNull()
        assertThat(insertReservation(ReservationStatus.PENDING, company, null)).isNull()
    }

    @Test
    fun `승인 그룹의 종료일이 시작일보다 앞이면 CHECK가 막고 없는 계약 대상은 FK가 막는다`() {
        val targetId = env.contractTarget()
        val group = { target: UUID, from: LocalDate, to: LocalDate ->
            stateOf(GROUP_INSERT, UUID.randomUUID(), UUID.randomUUID(), target, from, to, admin, OffsetDateTime.now(KST))
        }

        assertThat(group(targetId, start, start.minusDays(1))).isEqualTo(SQLSTATE_CHECK)
        assertThat(group(targetId, start, start)).isNull()
        assertThat(group(UUID.randomUUID(), start, end)).isEqualTo(SQLSTATE_FOREIGN_KEY)
    }

    @Test
    fun `설정은 만료 없음 한 줄로 시작하고 두 번째 줄과 1에서 365가 아닌 일수는 CHECK가 막는다`() {
        val rows = monitor.connection.use { connection ->
            connection.prepareStatement("SELECT id, default_hold_days FROM reservation.partner_booking_setting").use { statement ->
                statement.executeQuery().use { result ->
                    generateSequence { if (result.next()) result.getInt(1) to result.getObject(2) else null }.toList()
                }
            }
        }

        assertThat(rows).containsExactly(1 to null)
        assertThat(env.bookings.findSetting().defaultHoldDays).isNull()
        assertThat(stateOf("INSERT INTO reservation.partner_booking_setting (id, default_hold_days, updated_at) VALUES (2, NULL, now())"))
            .isEqualTo(SQLSTATE_CHECK)
        listOf(0, 366, -1).forEach { days ->
            assertThat(stateOf(SETTING_UPDATE, days)).describedAs("$days 일").isEqualTo(SQLSTATE_CHECK)
        }
        listOf(1, 365).forEach { days ->
            assertThat(stateOf(SETTING_UPDATE, days)).describedAs("$days 일").isNull()
        }
    }

    @Test
    fun `잠금 행 준비는 이미 있는 행을 그대로 두고 유니크 위반이 아닌 DB 오류는 그대로 던진다`() {
        val key = slotKey(env.stop())

        env.lockPreparer.prepare(key)
        env.lockPreparer.prepare(key)
        val thrown = catchThrowable { env.lockPreparer.prepare("slot:${UUID.randomUUID()}\u0000") }

        assertThat(env.lockRowCount(key)).isEqualTo(1)
        assertThat(thrown).isNotNull()
        assertThat(sqlStateOf(thrown)).isNotNull().isNotEqualTo("23505")
    }

    private companion object {

        const val SQLSTATE_DEADLOCK = "40P01"

        const val SQLSTATE_CHECK = "23514"

        const val SQLSTATE_FOREIGN_KEY = "23503"

        const val GROUP_INSERT = "INSERT INTO reservation.booking_approval_group (id, agency_id, contract_target_id, contract_start_date, " +
            "contract_end_date, approved_by, created_at) VALUES (?, ?, ?, ?, ?, ?, ?)"

        const val SETTING_UPDATE = "UPDATE reservation.partner_booking_setting SET default_hold_days = ? WHERE id = 1"
    }
}
