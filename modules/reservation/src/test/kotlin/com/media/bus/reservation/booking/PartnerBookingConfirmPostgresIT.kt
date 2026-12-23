package com.media.bus.reservation.booking

import com.media.bus.reservation.booking.dto.ConfirmNotes
import com.media.bus.reservation.booking.dto.ConfirmResult
import com.media.bus.reservation.booking.dto.ConfirmUpdateResult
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

/** 전체 확정과 확정 정보 수정이 다른 쓰기와 겹칠 때 교착(40P01) 없이 하나만 반영되는지와 V009 제약 (실제 PostgreSQL 필요, 기본 비활성) */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@EnabledIfEnvironmentVariable(named = "RESERVATION_IT_JDBC_URL", matches = ".+")
@Timeout(180)
@DisplayName("파트너 부킹 확정 PostgreSQL 검증")
class PartnerBookingConfirmPostgresIT {

    private val connectionName = "confirm-it-${UUID.randomUUID().toString().take(8)}"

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

    /** 회사의 정류장 [count]곳을 신청하고 승인해 부킹 ID를 돌려준다 */
    private fun approved(company: UUID, count: Int): List<UUID> = List(count) { env.bookApproved(company, env.stop()) }

    @Test
    fun `같은 정류장들을 반대 순서로 확정하는 두 요청이 동시에 오면 한쪽만 확정되고 다른 쪽은 모두 R0006이다`() {
        repeat(10) {
            val company = UUID.randomUUID()
            val ids = approved(company, 3)
            val forward = env.confirmOf(*ids.toTypedArray(), start = start, end = end)
            val backward = env.confirmOf(*ids.reversed().toTypedArray(), start = start.plusDays(1), end = end)

            val results = race(listOf({ env.bookings.confirm(admin, forward) }, { env.bookings.confirm(admin, backward) })).values()

            assertThat(results.count { it is ConfirmResult.Confirmed }).isEqualTo(1)
            val winner = results.indexOfFirst { it is ConfirmResult.Confirmed }
            val loserIds = if (winner == 0) ids.reversed() else ids
            assertThat(results[1 - winner].failedCodes())
                .containsExactlyElementsOf(loserIds.map { it to ReservationResult.RESERVATION_INVALID_STATE_TRANSITION.code })
            assertThat(ids.map { env.confirmGroupIdOf(it) }).containsOnly(results[winner].confirmedGroupId())
            assertThat(env.groupsOf(company)).hasSize(1)
            assertThat(ids.map { env.itemsOf(it).size }).containsOnly(1)
        }
    }

    @Test
    fun `두 정류장이 겹치는 두 확정이 반대 순서로 동시에 오면 진 쪽은 겹친 부킹만 R0006이고 제 부킹은 그대로다`() {
        repeat(10) {
            val company = UUID.randomUUID()
            val (onlyFirst, shared1, shared2, onlySecond) = approved(company, 4)
            val first = env.confirmOf(onlyFirst, shared1, shared2, start = start, end = end)
            val second = env.confirmOf(shared2, shared1, onlySecond, start = start, end = end)

            val results = race(listOf({ env.bookings.confirm(admin, first) }, { env.bookings.confirm(admin, second) })).values()

            assertThat(results.count { it is ConfirmResult.Confirmed }).isEqualTo(1)
            val firstWon = results[0] is ConfirmResult.Confirmed
            val loser = if (firstWon) results[1] else results[0]
            val loserOwn = if (firstWon) onlySecond else onlyFirst
            val loserShared = if (firstWon) listOf(shared2, shared1) else listOf(shared1, shared2)
            assertThat(loser.failedCodes())
                .containsExactlyElementsOf(loserShared.map { it to ReservationResult.RESERVATION_INVALID_STATE_TRANSITION.code })
            assertThat(env.saved(loserOwn).status).isEqualTo(ReservationStatus.APPROVED)
            assertThat(env.confirmGroupIdOf(loserOwn)).isNull()
            assertThat(env.itemsOf(loserOwn)).isEmpty()
            assertThat(env.groupsOf(company)).hasSize(1)
        }
    }

    @Test
    fun `계약 등록이 먼저 커밋되면 확정은 그 계약을 돌려주고 아무것도 저장하지 않는다`() {
        val company = UUID.randomUUID()
        val stop = env.stop()
        val id = env.bookApproved(company, stop)
        val command = env.confirmOf(id, start = start, end = end)

        val (created, confirmed) = queueOnSlot(
            stop,
            { env.contracts.createContract(contractRequest(stop)) },
            { env.bookings.confirm(admin, command) },
        )

        val contractId = (created.getOrThrow() as ContractResponse).id
        val failure = (confirmed.getOrThrow() as ConfirmResult).failures().single()
        assertThat(failure.errorCode).isEqualTo(ReservationResult.STOP_UNDER_CONTRACT.code)
        assertThat(failure.conflicts.map { it.contractId }).containsExactly(contractId)
        assertThat(env.saved(id).status).isEqualTo(ReservationStatus.APPROVED)
        assertThat(env.itemsOf(id)).isEmpty()
        assertThat(env.groupsOf(company)).isEmpty()
    }

    @Test
    fun `확정이 먼저 커밋되면 겹치는 계약도 저장된다`() {
        val company = UUID.randomUUID()
        val stop = env.stop()
        val id = env.bookApproved(company, stop)
        val command = env.confirmOf(id, start = start, end = end)

        val (confirmed, created) = queueOnSlot(
            stop,
            { env.bookings.confirm(admin, command) },
            { env.contracts.createContract(contractRequest(stop)) },
        )

        (confirmed.getOrThrow() as ConfirmResult).confirmedGroupId()
        assertThat(created.exceptionOrNull()).isNull()
        assertThat(env.contractCountOn(stop)).isEqualTo(1)
        assertThat(env.saved(id).status).isEqualTo(ReservationStatus.CONFIRMED)
    }

    @Test
    fun `가부킹 취소가 먼저 커밋되면 확정 전체가 R0006이고 그룹이 없다`() {
        val company = UUID.randomUUID()
        val (cancelled, other) = approved(company, 2)
        val command = env.confirmOf(cancelled, other, start = start, end = end)

        val confirmed = whileRowIsChanging(cancelled, ReservationStatus.REJECTED) { env.bookings.confirm(admin, command) }

        assertThat(confirmed.getOrThrow().failedCodes())
            .containsExactly(cancelled to ReservationResult.RESERVATION_INVALID_STATE_TRANSITION.code)
        assertThat(env.saved(other).status).isEqualTo(ReservationStatus.APPROVED)
        assertThat(env.confirmGroupIdOf(other)).isNull()
        assertThat(env.groupsOf(company)).isEmpty()
    }

    @Test
    fun `확정과 가부킹 취소가 동시에 오면 교착 없이 하나만 반영되고 가부킹 취소가 이기면 확정 전체가 R0006이다`() {
        repeat(10) {
            val company = UUID.randomUUID()
            val (target, other) = approved(company, 2)
            val command = env.confirmOf(target, other, start = start, end = end)

            val (confirmed, cancelled) = race(
                listOf<() -> Any>(
                    { env.bookings.confirm(admin, command) },
                    { env.bookings.cancelApproval(admin, target, "가부킹 취소") },
                ),
            )

            assertThat(sqlStateOf(confirmed.exceptionOrNull())).isNotEqualTo(SQLSTATE_DEADLOCK)
            assertThat(sqlStateOf(cancelled.exceptionOrNull())).isNotEqualTo(SQLSTATE_DEADLOCK)
            val result = confirmed.getOrThrow() as ConfirmResult

            if (result is ConfirmResult.Confirmed) {
                assertRejected(ReservationResult.RESERVATION_INVALID_STATE_TRANSITION) { cancelled.getOrThrow() }
                assertThat(listOf(target, other).map { env.saved(it).status }).containsOnly(ReservationStatus.CONFIRMED)
                assertThat(env.groupsOf(company)).hasSize(1)
            } else {
                assertThat(cancelled.exceptionOrNull()).isNull()
                assertThat(result.failedCodes()).containsExactly(target to ReservationResult.RESERVATION_INVALID_STATE_TRANSITION.code)
                assertThat(listOf(target, other).map { env.saved(it).status })
                    .containsExactly(ReservationStatus.REJECTED, ReservationStatus.APPROVED)
                assertThat(env.groupsOf(company)).isEmpty()
            }
        }
    }

    @Test
    fun `확정과 만료 정리가 겹치면 하나만 반영되고 만료가 이기면 확정 전체가 R0006이다`() {
        repeat(10) {
            val company = UUID.randomUUID()
            val (overdue, live) = approved(company, 2)
            env.passHold(overdue)
            val command = env.confirmOf(overdue, live, start = start, end = end)

            val (confirmed, swept) = race(
                listOf<() -> Any>(
                    { env.bookings.confirm(admin, command) },
                    { env.reservations.expireOverdueHolds() },
                ),
            )

            assertThat(swept.exceptionOrNull()).isNull()
            val result = confirmed.getOrThrow() as ConfirmResult

            if (result is ConfirmResult.Confirmed) {
                assertThat(listOf(overdue, live).map { env.saved(it).status }).containsOnly(ReservationStatus.CONFIRMED)
                assertThat(env.saved(overdue).holdExpiresAt).isNull()
                assertThat(env.historyOf(overdue).map { it.action })
                    .containsExactly(BookingAction.REQUESTED, BookingAction.APPROVED, BookingAction.CONFIRMED)
            } else {
                assertThat(result.failedCodes()).containsExactly(overdue to ReservationResult.RESERVATION_INVALID_STATE_TRANSITION.code)
                assertThat(listOf(overdue, live).map { env.saved(it).status })
                    .containsExactly(ReservationStatus.EXPIRED, ReservationStatus.APPROVED)
                assertThat(env.historyOf(overdue).map { it.action })
                    .containsExactly(BookingAction.REQUESTED, BookingAction.APPROVED, BookingAction.EXPIRED)
                assertThat(env.groupsOf(company)).isEmpty()
            }
        }
    }

    @Test
    fun `확정과 다른 회사의 넘겨받기가 겹치면 하나만 반영된다`() {
        repeat(10) {
            val stop = env.stop()
            val overdue = env.bookApproved(UUID.randomUUID(), stop).also { env.passHold(it) }
            val command = env.confirmOf(overdue, start = start, end = end)

            val (confirmed, applied) = race(
                listOf<() -> Any>(
                    { env.bookings.confirm(admin, command) },
                    { env.applyOne(UUID.randomUUID(), stop) },
                ),
            )

            val result = confirmed.getOrThrow() as ConfirmResult
            val item = applied.getOrThrow() as PartnerBookingItem

            if (result is ConfirmResult.Confirmed) {
                item.assertFailed(ReservationResult.STOP_ALREADY_BOOKED)
                assertThat(env.savedOn(stop).map { it.id to it.status }).containsExactly(overdue to ReservationStatus.CONFIRMED)
            } else {
                item.assertBooked()
                assertThat(result.failedCodes()).containsExactly(overdue to ReservationResult.RESERVATION_INVALID_STATE_TRANSITION.code)
                assertThat(env.savedOn(stop).associate { it.id to it.status })
                    .isEqualTo(mapOf(overdue to ReservationStatus.EXPIRED, item.bookingId to ReservationStatus.PENDING))
            }
        }
    }

    @Test
    fun `같은 부킹의 확정 정보 수정 둘이 겹쳐도 둘 다 반영되고 마지막 그룹이 앞 그룹을 가리킨다`() {
        repeat(5) {
            val id = env.bookApproved(UUID.randomUUID(), env.stop())
            val firstGroup = env.confirmAll(id, start = start, end = end)
            val updates = listOf(1L, 2L).map { days ->
                updateOf(id, start = start.plusDays(days), end = end.plusDays(days), targetId = env.contractTarget())
            }

            val results = race(updates.map { command -> { env.bookings.updateConfirm(admin, command) } }).values()

            val groups = results.map { it.updated().groupId }
            val last = env.confirmGroupIdOf(id)
            assertThat(groups).contains(last)
            val earlier = groups.single { it != last }
            assertThat(env.savedGroup(checkNotNull(last)).previousGroupId).isEqualTo(earlier)
            assertThat(env.savedGroup(earlier).previousGroupId).isEqualTo(firstGroup)
            val lastResult = results[groups.indexOf(last)] as ConfirmUpdateResult.Updated
            assertThat(lastResult.previousGroups.map { it.groupId }).containsOnly(earlier)
            assertThat(env.itemsOf(id).map { it.groupId }).containsExactlyInAnyOrder(firstGroup, earlier, last)
            assertThat(env.historyOf(id).map { it.action }).containsExactly(
                BookingAction.REQUESTED,
                BookingAction.APPROVED,
                BookingAction.CONFIRMED,
                BookingAction.CONFIRM_UPDATED,
                BookingAction.CONFIRM_UPDATED,
            )
        }
    }

    @Test
    fun `확정 정보 수정과 글자 칸 수정이 겹쳐도 교착 없이 둘 다 반영되고 고친 글자가 지금 줄에 남는다`() {
        repeat(10) {
            val id = env.bookApproved(UUID.randomUUID(), env.stop())
            env.confirmAll(id, start = start, end = end, items = listOf(env.itemOf(id, notes = ConfirmNotes("처음 시안", null, null, null))))
            val notes = ConfirmNotes("고친 시안", "고친 보고", null, "고친 비고")
            val update = updateOf(id, start = start.plusDays(1), end = end.plusDays(1), targetId = env.contractTarget())

            val results = race(
                listOf<() -> Any>(
                    { env.bookings.updateConfirm(admin, update) },
                    { env.bookings.updateConfirmNotes(admin, id, notes) },
                ),
            ).values()

            val newGroup = (results[0] as ConfirmUpdateResult).updated().groupId
            assertThat(env.confirmGroupIdOf(id)).isEqualTo(newGroup)
            assertThat(env.currentItem(id)?.notes).isEqualTo(notes)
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

    /** 계약 대상과 확정 그룹을 바로 넣고 그룹 ID를 돌려준다 */
    private fun insertGroup(agencyId: UUID): UUID {
        val targetId = env.contractTarget()
        val groupId = UUID.randomUUID()
        val inserted = monitor.connection.use { connection ->
            connection.prepareStatement(GROUP_INSERT).use { statement ->
                listOf(groupId, agencyId, targetId, today(), start, end, "MONTHLY", admin, OffsetDateTime.now(KST))
                    .forEachIndexed { index, value -> statement.setObject(index + 1, value) }
                statement.executeUpdate()
            }
        }
        assertThat(inserted).isEqualTo(1)

        return groupId
    }

    private fun insertReservation(
        status: ReservationStatus,
        channel: BookingChannel,
        agencyId: UUID?,
        confirmGroupId: UUID?,
        holdExpiresAt: OffsetDateTime? = null,
    ): String? {
        val now = OffsetDateTime.now(KST)

        return stateOf(
            "INSERT INTO reservation.reservation (id, member_id, stop_id, slot_no, status, hold_expires_at, consultation_requested_at, " +
                "desired_contract_start_date, channel, agency_id, confirm_group_id) VALUES (?, ?, ?, 1, ?, ?, ?, ?, ?, ?, ?)",
            UUID.randomUUID(),
            UUID.randomUUID(),
            env.stop().id,
            status.name,
            holdExpiresAt,
            now,
            start,
            channel.name,
            agencyId,
            confirmGroupId,
        )
    }

    @Test
    fun `그룹 없는 확정과 회원의 확정과 만료가 있는 확정은 CHECK가 막고 없는 그룹은 FK가 막는다`() {
        val company = UUID.randomUUID()
        val groupId = insertGroup(company)
        val later = OffsetDateTime.now(KST).plusDays(7)

        assertThat(insertReservation(ReservationStatus.CONFIRMED, BookingChannel.PARTNER, company, null)).isEqualTo(SQLSTATE_CHECK)
        assertThat(insertReservation(ReservationStatus.CONFIRMED, BookingChannel.MEMBER, null, groupId)).isEqualTo(SQLSTATE_CHECK)
        assertThat(insertReservation(ReservationStatus.CONFIRMED, BookingChannel.PARTNER, company, groupId, later)).isEqualTo(SQLSTATE_CHECK)
        assertThat(insertReservation(ReservationStatus.CONFIRMED, BookingChannel.PARTNER, company, UUID.randomUUID()))
            .isEqualTo(SQLSTATE_FOREIGN_KEY)
        assertThat(insertReservation(ReservationStatus.CONFIRMED, BookingChannel.PARTNER, company, groupId)).isNull()
    }

    @Test
    fun `그룹 없는 파트너 가부킹 완료는 저장되고 되돌린 가부킹 완료와 반려는 앞 그룹을 가리킬 수 있다`() {
        val company = UUID.randomUUID()
        val groupId = insertGroup(company)
        val later = OffsetDateTime.now(KST).plusDays(7)

        assertThat(insertReservation(ReservationStatus.APPROVED, BookingChannel.PARTNER, company, null)).isNull()
        assertThat(insertReservation(ReservationStatus.APPROVED, BookingChannel.PARTNER, company, null, later)).isNull()
        assertThat(insertReservation(ReservationStatus.APPROVED, BookingChannel.PARTNER, company, groupId)).isNull()
        assertThat(insertReservation(ReservationStatus.REJECTED, BookingChannel.PARTNER, company, groupId)).isNull()
        assertThat(insertReservation(ReservationStatus.PENDING, BookingChannel.PARTNER, company, null, later)).isNull()
    }

    @Test
    fun `서비스로 확정한 부킹은 제약을 지키고 확정된 부킹이 있어도 만료 정리가 돈다`() {
        val company = UUID.randomUUID()
        val confirmed = approved(company, 1).single().also { env.confirmAll(it) }
        val reverted = approved(company, 1).single().also {
            env.confirmAll(it)
            env.bookings.revertConfirm(admin, it, "되돌리기")
        }
        val overduePending = env.book(company, env.stop()).also { env.passHold(it) }
        val overdueApproved = env.bookApproved(company, env.stop()).also { env.passHold(it) }

        env.reservations.expireOverdueHolds()

        assertThat(env.saved(confirmed).status).isEqualTo(ReservationStatus.CONFIRMED)
        assertThat(env.saved(reverted).status).isEqualTo(ReservationStatus.APPROVED)
        assertThat(listOf(overduePending, overdueApproved).map { env.saved(it).status }).containsOnly(ReservationStatus.EXPIRED)
    }

    @Test
    fun `확정 그룹의 종료일이 시작일보다 앞이거나 납부 방식이 정한 값이 아니면 CHECK가 막고 없는 계약 대상은 FK가 막는다`() {
        val targetId = env.contractTarget()
        val group = { target: UUID, from: LocalDate, to: LocalDate, paymentType: String ->
            stateOf(GROUP_INSERT, UUID.randomUUID(), UUID.randomUUID(), target, today(), from, to, paymentType, admin, OffsetDateTime.now(KST))
        }

        assertThat(group(targetId, start, start.minusDays(1), "MONTHLY")).isEqualTo(SQLSTATE_CHECK)
        assertThat(group(targetId, start, start, "WEEKLY")).isEqualTo(SQLSTATE_CHECK)
        assertThat(group(targetId, start, start, "MONTHLY")).isNull()
        assertThat(group(targetId, today().minusDays(10), start, "LUMP_SUM")).isNull()
        assertThat(group(UUID.randomUUID(), start, end, "MONTHLY")).isEqualTo(SQLSTATE_FOREIGN_KEY)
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

        const val GROUP_INSERT = "INSERT INTO reservation.booking_confirm_group (id, agency_id, contract_target_id, booking_date, " +
            "contract_start_date, contract_end_date, payment_type, confirmed_by, created_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)"

        const val SETTING_UPDATE = "UPDATE reservation.partner_booking_setting SET default_hold_days = ? WHERE id = 1"
    }
}
