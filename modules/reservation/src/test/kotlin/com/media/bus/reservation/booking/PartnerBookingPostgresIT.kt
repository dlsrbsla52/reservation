package com.media.bus.reservation.booking

import com.media.bus.reservation.booking.dto.PartnerBookingItem
import com.media.bus.reservation.booking.entity.enums.BookingAction
import com.media.bus.reservation.booking.lock.BookingLockKey
import com.media.bus.reservation.contract.dto.request.CreateContractRequest
import com.media.bus.reservation.contract.entity.enums.PaymentCycle
import com.media.bus.reservation.contract.entity.enums.PaymentMethod
import com.media.bus.reservation.reservation.dto.request.CompleteToContractRequest
import com.media.bus.reservation.reservation.dto.response.StopInfo
import com.media.bus.reservation.reservation.entity.ReservationTable
import com.media.bus.reservation.reservation.entity.enums.BookingChannel
import com.media.bus.reservation.reservation.entity.enums.ReservationStatus
import com.media.bus.reservation.reservation.hold.HoldProperties
import com.media.bus.reservation.reservation.result.ReservationResult
import com.media.bus.reservation.slot.StopSlot
import com.media.bus.reservation.support.*
import com.media.bus.reservation.support.InMemoryHoldGate.Mode
import org.assertj.core.api.Assertions.assertThat
import org.awaitility.Awaitility.await
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.update
import org.junit.jupiter.api.*
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.EnumSource
import org.springframework.jdbc.datasource.DriverManagerDataSource
import java.math.BigDecimal
import java.sql.SQLException
import java.time.Duration
import java.time.OffsetDateTime
import java.util.*
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit

/** 부킹이 두 번 잡히지 않는지와 교착이 없는지를 본다 (실제 PostgreSQL 필요, 기본 비활성) */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@EnabledIfEnvironmentVariable(named = "RESERVATION_IT_JDBC_URL", matches = ".+")
@Timeout(120)
@DisplayName("파트너 부킹 PostgreSQL 동시성 검증")
class PartnerBookingPostgresIT {

    private val connectionName = "booking-it-${UUID.randomUUID().toString().take(8)}"

    private val pool = Executors.newCachedThreadPool()
    private val startDate = today().plusDays(30)

    private lateinit var monitor: DriverManagerDataSource
    private lateinit var env: BookingTestEnv

    @BeforeAll
    fun setUp() {
        monitor = dataSource("$connectionName-monitor")
        BookingTestEnv.migratePostgres(monitor)
        env = BookingTestEnv(dataSource(connectionName))
    }

    @BeforeEach
    fun resetRedis() {
        env.redis.mode = Mode.NORMAL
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

    /** DB 잠금을 기다리는 이 테스트의 연결 수 */
    private fun lockWaiters(): Int = monitor.connection.use { connection ->
        connection.prepareStatement(
            "SELECT count(*) FROM pg_stat_activity WHERE application_name = ? AND wait_event_type = 'Lock'",
        ).use { statement ->
            statement.setString(1, connectionName)
            statement.executeQuery().use { if (it.next()) it.getInt(1) else 0 }
        }
    }

    /** DB 잠금을 기다리는 연결이 [count]개가 될 때까지 기다린다. 아무도 기다리지 않으면 실패한다 */
    private fun awaitLockWaiters(count: Int) {
        await("DB 잠금을 기다리는 연결 ${count}개").atMost(Duration.ofSeconds(10)).pollInterval(Duration.ofMillis(20)).until {
            lockWaiters() >= count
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

    private fun contractRequest(stop: StopInfo) = CreateContractRequest(
        stopId = stop.id,
        contractName = "테스트 계약",
        totalAmount = BigDecimal("1000"),
        payAmount = null,
        paymentCycle = PaymentCycle.MONTHLY,
        paymentMethod = PaymentMethod.BANK_TRANSFER,
        memberId = null,
        note = null,
        contractStartDate = today().kst(),
        contractEndDate = today().plusDays(365).kst(),
    )

    private val completeRequest = CompleteToContractRequest(
        contractName = "테스트 계약",
        totalAmount = BigDecimal("1000"),
        payAmount = null,
        paymentCycle = PaymentCycle.MONTHLY,
        paymentMethod = PaymentMethod.BANK_TRANSFER,
        contractStartDate = today().kst(),
        contractEndDate = today().plusDays(365).kst(),
        note = null,
    )

    private fun consultingReservation(stop: StopInfo): UUID = env.reserved(UUID.randomUUID(), stop).also {
        env.reservations.updateReservationStatus(it, ReservationStatus.CONSULTING, null)
    }

    /** 상담 중인 예약의 계약 전환과 새 신청이 겹친 결과가 맞는지 확인한다 */
    private fun assertConvertedOnce(
        stop: StopInfo,
        reservationId: UUID,
        converted: Result<Any>,
        applied: Result<Any>,
    ) {
        assertThat(converted.exceptionOrNull()).isNull()
        (applied.getOrThrow() as PartnerBookingItem).assertFailed(ReservationResult.STOP_ALREADY_BOOKED)
        assertThat(env.savedOn(stop).map { it.id to it.status }).containsExactly(reservationId to ReservationStatus.COMPLETED)
        assertThat(env.contractCountOn(stop)).isEqualTo(1)
    }

    @ParameterizedTest
    @EnumSource(Mode::class)
    fun `회원 15명과 파트너 15명이 같은 정류장을 동시에 신청하면 Redis 상태와 상관없이 한 건만 저장된다`(mode: Mode) {
        env.redis.mode = mode

        repeat(5) {
            val stop = env.stop()
            val members = List(15) { { env.reserve(UUID.randomUUID(), stop).errorCode } }
            val partners = List(15) { { env.applyOne(UUID.randomUUID(), stop).errorCode } }

            val codes = race(members + partners).map { it.getOrThrow() }

            val memberCodes = codes.take(15)
            val partnerCodes = codes.drop(15)
            assertThat(codes.count { it == null }).isEqualTo(1)
            assertThat(memberCodes.filterNotNull()).allMatch { it == ReservationResult.STOP_ALREADY_HELD.code }
            assertThat(partnerCodes.filterNotNull()).allMatch { it == ReservationResult.STOP_ALREADY_BOOKED.code }

            val saved = env.savedOn(stop).single()
            val memberWon = memberCodes.any { it == null }
            assertThat(saved.status).isEqualTo(ReservationStatus.PENDING)
            assertThat(saved.channel).isEqualTo(if (memberWon) BookingChannel.MEMBER else BookingChannel.PARTNER)
            assertThat(env.historyOf(saved.id).map { it.action }).isEqualTo(if (memberWon) emptyList() else listOf(BookingAction.REQUESTED))
            assertThat(env.consultationsOf(saved.id)).isEqualTo(if (memberWon) listOf(ReservationStatus.PENDING) else emptyList())
        }
    }

    @ParameterizedTest
    @EnumSource(Mode::class)
    fun `만료됐지만 정리되지 않은 부킹에 회원과 파트너가 몰려도 한 명만 넘겨받고 만료 이력은 한 줄이다`(mode: Mode) {
        val stop = env.stop()
        val overdue = env.book(UUID.randomUUID(), stop).also { env.passHold(it) }
        env.redis.clear(stop.id)
        env.redis.mode = mode

        val codes = race(
            List(10) { { env.reserve(UUID.randomUUID(), stop).errorCode } } +
                List(10) { { env.applyOne(UUID.randomUUID(), stop).errorCode } },
        ).map { it.getOrThrow() }

        assertThat(codes.count { it == null }).isEqualTo(1)
        assertThat(codes.take(10).filterNotNull()).allMatch { it == ReservationResult.STOP_ALREADY_HELD.code }
        assertThat(codes.drop(10).filterNotNull()).allMatch { it == ReservationResult.STOP_ALREADY_BOOKED.code }
        assertThat(env.savedOn(stop).map { it.status }).containsExactlyInAnyOrder(ReservationStatus.EXPIRED, ReservationStatus.PENDING)
        assertThat(env.saved(overdue).status).isEqualTo(ReservationStatus.EXPIRED)
        assertThat(env.historyOf(overdue).map { it.action }).containsExactly(BookingAction.REQUESTED, BookingAction.EXPIRED)
    }

    @Test
    fun `저장 중인 계약이 있으면 겹친 신청은 기다렸다가 그 계약을 보고 실패한다`() {
        env.redis.mode = Mode.DOWN
        val stop = env.stop()
        env.lockPreparer.prepare(slotKey(stop))

        val (partner, member) = env.tx {
            env.contractService.createContract(stop, contractRequest(stop))
            val partner = submit { env.applyOne(UUID.randomUUID(), stop, startDate).errorCode }
            awaitLockWaiters(1)
            val member = submit { env.reserve(UUID.randomUUID(), stop, startDate).errorCode }
            awaitLockWaiters(2)
            partner to member
        }

        assertThat(partner.await().getOrThrow()).isEqualTo(ReservationResult.STOP_ALREADY_BOOKED.code)
        assertThat(member.await().getOrThrow()).isEqualTo(ReservationResult.STOP_UNDER_CONTRACT.code)
        assertThat(env.savedOn(stop)).isEmpty()
    }

    @Test
    fun `새 신청이 계약 전환보다 먼저 정류장 잠금을 얻어도 교착되지 않는다`() {
        env.redis.mode = Mode.DOWN
        val stop = env.stop()
        val reservationId = consultingReservation(stop)

        val (applied, converted) = queueOnSlot(
            stop,
            { env.applyOne(UUID.randomUUID(), stop, startDate) },
            { env.reservations.completeReservationToContract(reservationId, completeRequest) },
        )

        assertConvertedOnce(stop, reservationId, converted, applied)
    }

    @Test
    fun `계약 전환이 새 신청보다 먼저 정류장 잠금을 얻으면 신청은 새 계약을 보고 실패한다`() {
        env.redis.mode = Mode.DOWN
        val stop = env.stop()
        val reservationId = consultingReservation(stop)

        val (converted, applied) = queueOnSlot(
            stop,
            { env.reservations.completeReservationToContract(reservationId, completeRequest) },
            { env.applyOne(UUID.randomUUID(), stop, startDate) },
        )

        assertConvertedOnce(stop, reservationId, converted, applied)
    }

    @Test
    fun `계약 전환과 새 신청 여러 건이 동시에 와도 전환은 성공하고 새 부킹은 생기지 않는다`() {
        env.redis.mode = Mode.DOWN

        repeat(10) {
            val stop = env.stop()
            val reservationId = consultingReservation(stop)
            val convert: () -> String? = {
                env.reservations.completeReservationToContract(reservationId, completeRequest)
                null
            }
            val members = List(3) { { env.reserve(UUID.randomUUID(), stop, startDate).errorCode } }
            val partners = List(3) { { env.applyOne(UUID.randomUUID(), stop, startDate).errorCode } }

            val codes = race(listOf(convert) + members + partners).map { it.getOrThrow() }

            assertThat(codes.subList(1, 4))
                .allMatch { it == ReservationResult.STOP_ALREADY_HELD.code || it == ReservationResult.STOP_UNDER_CONTRACT.code }
            assertThat(codes.drop(4)).containsOnly(ReservationResult.STOP_ALREADY_BOOKED.code)
            assertThat(env.savedOn(stop).map { it.status }).containsExactly(ReservationStatus.COMPLETED)
            assertThat(env.contractCountOn(stop)).isEqualTo(1)
        }
    }

    @Test
    fun `승인과 새 신청이 겹쳐도 교착되지 않고 승인만 반영된다`() {
        env.redis.mode = Mode.DOWN
        val stop = env.stop()
        val bookingId = env.book(UUID.randomUUID(), stop)
        env.lockPreparer.prepare(slotKey(stop))

        val (applying, approving) = env.tx {
            env.locks.lock(slotKey(stop))
            val applying = submit { env.applyOne(UUID.randomUUID(), stop) }.also { awaitLockWaiters(1) }
            val approving = submit { env.bookings.approve(UUID.randomUUID(), bookingId, null) }
            await("승인이 끝나거나 잠금을 기다림").atMost(Duration.ofSeconds(10)).pollInterval(Duration.ofMillis(20)).until {
                approving.isDone || lockWaiters() >= 2
            }
            applying to approving
        }
        val applied = applying.await()
        val approved = approving.await()

        assertThat(approved.exceptionOrNull()).isNull()
        (applied.getOrThrow() as PartnerBookingItem).assertFailed(ReservationResult.STOP_ALREADY_BOOKED)
        assertThat(env.savedOn(stop).map { it.id to it.status }).containsExactly(bookingId to ReservationStatus.APPROVED)
        assertThat(env.historyOf(bookingId).map { it.action }).containsExactly(BookingAction.REQUESTED, BookingAction.APPROVED)
    }

    @Test
    fun `같은 회사 계정 4개가 다섯 곳씩 동시에 신청해도 회사 한도를 넘지 않는다`() {
        val limit = 3

        BookingTestEnv(dataSource(connectionName), HoldProperties(maxActivePerAgency = limit)).use { limited ->
            repeat(10) {
                val agency = UUID.randomUUID()

                val items = race(
                    List(4) {
                        val stops = Array(5) { limited.stop() }
                        val task = { limited.apply(agency, *stops).items }
                        task
                    },
                ).flatMap { it.getOrThrow() }

                val saved = limited.savedBy(agency)
                assertThat(items).hasSize(20)
                assertThat(saved).hasSizeBetween(1, limit).hasSize(items.count { it.success })
                assertThat(items.mapNotNull { it.errorCode })
                    .isSubsetOf(ReservationResult.RESERVATION_LIMIT_EXCEEDED.code, ReservationResult.RESERVATION_IN_PROGRESS.code)
                assertThat(limited.bookings.findQuota(agency).used).isEqualTo(saved.size.toLong())
            }
        }
    }

    @Test
    fun `같은 회사 계정 4개가 서로 다른 정류장을 동시에 신청하면 모두 잡힌다`() {
        val agency = UUID.randomUUID()

        val batches = race(
            List(4) {
                val stops = Array(5) { env.stop() }
                val task = { env.apply(agency, *stops) }
                task
            },
        ).map { it.getOrThrow() }

        batches.flatMap { it.items }.forEach { it.assertBooked() }
        assertThat(env.savedBy(agency)).hasSize(20)
        assertThat(env.savedBy(agency).map { it.bookingGroupId }.toSet())
            .containsExactlyInAnyOrderElementsOf(batches.map { it.bookingGroupId })
    }

    @Test
    fun `회사 잠금이 끝까지 겹치면 Redis 잠금을 놓지 않고 기다리다 R0014로 끝난다`() {
        val agency = UUID.randomUUID()
        val stop = env.stop()

        val item = whileAgencyIsBusy(env, agency) { env.applyOne(agency, stop) }

        item.assertFailed(ReservationResult.RESERVATION_IN_PROGRESS)
        assertThat(env.redis.acquiredCount(stop.id)).isEqualTo(1)
        assertThat(env.savedOn(stop)).isEmpty()
        assertThat(env.reserve(UUID.randomUUID(), stop).errorCode).isNull()
    }

    @Test
    fun `회사 잠금이 겹치면 한도와 계약보다 먼저 R0014가 나오고 등급이 없으면 R0015가 더 먼저다`() {
        BookingTestEnv(dataSource(connectionName), HoldProperties(maxActivePerAgency = 1)).use { limited ->
            val agency = UUID.randomUUID()
            limited.book(agency, limited.stop())
            val contracted = limited.stop()
            limited.insertContract(contracted, startDate.kst(), startDate.plusDays(1).kst())
            val ungraded = limited.stop(bookable = false)

            val (first, second) = whileAgencyIsBusy(limited, agency) {
                limited.applyOne(agency, contracted, startDate) to limited.applyOne(agency, ungraded, startDate)
            }

            first.assertFailed(ReservationResult.RESERVATION_IN_PROGRESS)
            second.assertFailed(ReservationResult.STOP_NOT_BOOKABLE)
        }
    }

    /** 같은 회사의 다른 신청이 끝나지 않은 동안 [block]을 다른 스레드에서 끝까지 실행한다 */
    private fun <T> whileAgencyIsBusy(
        target: BookingTestEnv,
        agency: UUID,
        block: () -> T,
    ): T {
        target.lockPreparer.prepare(BookingLockKey.agency(agency))

        return target.tx {
            check(target.locks.tryLock(BookingLockKey.agency(agency)))
            submit(block).await()
        }.getOrThrow()
    }

    @Test
    fun `승인과 파트너 취소가 겹치면 하나만 반영되고 이력도 하나다`() {
        val agency = UUID.randomUUID()

        repeat(10) {
            val id = env.book(agency, env.stop())

            val (approved, cancelled) = race(
                listOf<() -> Any>(
                    { env.bookings.approve(UUID.randomUUID(), id, null) },
                    { env.bookings.cancel(agency, UUID.randomUUID(), id) },
                ),
            )

            if (approved.isSuccess) {
                assertRejected(ReservationResult.RESERVATION_NOT_CANCELLABLE) { cancelled.getOrThrow() }
                assertDecided(id, ReservationStatus.APPROVED, BookingAction.APPROVED)
            } else {
                assertThat(cancelled.exceptionOrNull()).isNull()
                assertRejected(ReservationResult.RESERVATION_INVALID_STATE_TRANSITION) { approved.getOrThrow() }
                assertDecided(id, ReservationStatus.CANCELLED, BookingAction.CANCELLED)
            }
        }
    }

    @Test
    fun `승인과 만료가 겹치면 하나만 반영되고 이력도 하나다`() {
        repeat(10) {
            val id = env.book(UUID.randomUUID(), env.stop()).also { env.passHold(it) }

            val (approved, expired) = race(
                listOf<() -> Any>(
                    { env.bookings.approve(UUID.randomUUID(), id, null) },
                    { env.reservations.expireOverdueHolds() },
                ),
            )

            assertThat(expired.exceptionOrNull()).isNull()

            if (approved.isSuccess) {
                assertDecided(id, ReservationStatus.APPROVED, BookingAction.APPROVED)
            } else {
                assertRejected(ReservationResult.RESERVATION_INVALID_STATE_TRANSITION) { approved.getOrThrow() }
                assertDecided(id, ReservationStatus.EXPIRED, BookingAction.EXPIRED)
            }
        }
    }

    private fun assertDecided(
        id: UUID,
        status: ReservationStatus,
        action: BookingAction,
    ) {
        assertThat(env.saved(id).status).isEqualTo(status)
        assertThat(env.historyOf(id).map { it.action }).containsExactly(BookingAction.REQUESTED, action)
    }

    /** 부킹 행을 [status]로 바꾸는 다른 트랜잭션이 커밋되기 전에 [task]를 시작해 그 결과를 돌려준다. 확정으로 바꿀 때는 [confirmGroupId]도 넣고 만료를 비운다 */
    private fun <T> whileRowIsChanging(
        id: UUID,
        status: ReservationStatus,
        confirmGroupId: UUID? = null,
        task: () -> T,
    ): Result<T> = env.tx {
        ReservationTable.update({ ReservationTable.id eq id }) {
            it[ReservationTable.status] = status
            confirmGroupId?.let { groupId ->
                it[ReservationTable.confirmGroupId] = groupId
                it[ReservationTable.holdExpiresAt] = null
            }
        }
        submit(task).also { awaitLockWaiters(1) }
    }.await()

    @Test
    fun `부킹 행을 기다리는 동안 상태가 바뀌면 바뀐 상태로 판단한다`() {
        val agency = UUID.randomUUID()
        val cancelledFirst = env.book(agency, env.stop())
        val approvedFirst = env.book(agency, env.stop())
        val confirmedFirst = env.bookApproved(agency, env.stop())

        val approved = whileRowIsChanging(cancelledFirst, ReservationStatus.CANCELLED) {
            env.bookings.approve(UUID.randomUUID(), cancelledFirst, null)
        }
        val cancelled = whileRowIsChanging(approvedFirst, ReservationStatus.APPROVED) {
            env.bookings.cancel(agency, UUID.randomUUID(), approvedFirst)
        }
        val approvalCancelled = whileRowIsChanging(confirmedFirst, ReservationStatus.CONFIRMED, insertGroupDirectly(agency)) {
            env.bookings.cancelApproval(UUID.randomUUID(), confirmedFirst, "가부킹 취소")
        }

        assertRejected(ReservationResult.RESERVATION_INVALID_STATE_TRANSITION) { approved.getOrThrow() }
        assertRejected(ReservationResult.RESERVATION_NOT_CANCELLABLE) { cancelled.getOrThrow() }
        assertRejected(ReservationResult.RESERVATION_INVALID_STATE_TRANSITION) { approvalCancelled.getOrThrow() }
        assertThat(env.saved(cancelledFirst).status).isEqualTo(ReservationStatus.CANCELLED)
        assertThat(env.saved(approvedFirst).status).isEqualTo(ReservationStatus.APPROVED)
        assertThat(env.saved(confirmedFirst).status).isEqualTo(ReservationStatus.CONFIRMED)
        assertThat(listOf(cancelledFirst, approvedFirst).flatMap { env.historyOf(it) }).hasSize(2)
        assertThat(env.historyOf(confirmedFirst)).hasSize(2)
    }

    @Test
    fun `같은 잠금 행을 동시에 만들어도 오류 없이 한 줄만 생긴다`() {
        val key = slotKey(env.stop())

        val results = race(List(20) { { env.lockPreparer.prepare(key) } })

        assertThat(results.mapNotNull { it.exceptionOrNull() }).isEmpty()
        assertThat(env.lockRowCount(key)).isEqualTo(1)
    }

    @Test
    fun `잠근 행은 트랜잭션이 끝날 때까지 기다리지 않는 쪽은 false고 기다리는 쪽은 끝난 뒤에 얻는다`() {
        val key = slotKey(env.stop())
        env.lockPreparer.prepare(key)

        val (busy, waiting) = env.tx {
            env.locks.lock(key)
            val busy = submit { env.tx { env.locks.tryLock(key) } }.await()
            val waiting = submit { env.tx { env.locks.lock(key) } }
            awaitLockWaiters(1)
            busy to waiting
        }

        assertThat(busy.getOrThrow()).isFalse()
        assertThat(waiting.await().exceptionOrNull()).isNull()
        assertThat(env.tx { env.locks.tryLock(key) }).isTrue()
    }

    /** 서비스를 거치지 않고 한 줄을 넣는다. 실패하면 SQLSTATE를 돌려준다 */
    private fun insertDirectly(
        stop: StopInfo,
        channel: BookingChannel,
        status: ReservationStatus,
        agencyId: UUID?,
        confirmGroupId: UUID? = null,
    ): String? = monitor.connection.use { connection ->
        connection.prepareStatement(
            "INSERT INTO reservation.reservation (id, member_id, stop_id, slot_no, status, hold_expires_at, consultation_requested_at, " +
                "desired_contract_start_date, channel, agency_id, confirm_group_id) VALUES (?, ?, ?, 1, ?, ?, ?, ?, ?, ?, ?)",
        ).use { statement ->
            val now = OffsetDateTime.now(KST)
            val holdExpiresAt = now.plusDays(7).takeIf { status != ReservationStatus.CONFIRMED }
            val values = listOf(UUID.randomUUID(), UUID.randomUUID(), stop.id, status.name, holdExpiresAt, now, startDate, channel.name)
            (values + listOf(agencyId, confirmGroupId))
                .forEachIndexed { index, value -> statement.setObject(index + 1, value) }

            try {
                statement.executeUpdate()
                null
            } catch (e: SQLException) {
                e.sqlState
            }
        }
    }

    /** 서비스를 거치지 않고 계약 대상과 확정 그룹을 넣고 그룹 ID를 돌려준다 */
    private fun insertGroupDirectly(agencyId: UUID): UUID = monitor.connection.use { connection ->
        val targetId = UUID.randomUUID()
        val groupId = UUID.randomUUID()
        val admin = UUID.randomUUID()
        connection.prepareStatement(
            "INSERT INTO reservation.contract_target (id, name, status, created_by, updated_by) VALUES (?, '테스트 대상', 'ACTIVE', ?, ?)",
        ).use { statement ->
            listOf(targetId, admin, admin).forEachIndexed { index, value -> statement.setObject(index + 1, value) }
            statement.executeUpdate()
        }
        connection.prepareStatement(
            "INSERT INTO reservation.booking_confirm_group (id, agency_id, contract_target_id, booking_date, contract_start_date, " +
                "contract_end_date, payment_type, confirmed_by, created_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)",
        ).use { statement ->
            listOf(groupId, agencyId, targetId, today(), startDate, startDate.plusDays(29), "MONTHLY", admin, OffsetDateTime.now(KST))
                .forEachIndexed { index, value -> statement.setObject(index + 1, value) }
            statement.executeUpdate()
        }

        groupId
    }

    @Test
    fun `잠금 없이 직접 저장해도 진행 중인 예약은 정류장마다 한 줄만 들어간다`() {
        val agency = UUID.randomUUID()
        val groupId = insertGroupDirectly(agency)
        val groupOf = { row: Triple<BookingChannel, ReservationStatus, UUID?> -> groupId.takeIf { row.second == ReservationStatus.CONFIRMED } }
        val rows = listOf(
            Triple(BookingChannel.MEMBER, ReservationStatus.PENDING, null),
            Triple(BookingChannel.MEMBER, ReservationStatus.CONSULTING, null),
            Triple(BookingChannel.PARTNER, ReservationStatus.PENDING, agency),
            Triple(BookingChannel.PARTNER, ReservationStatus.APPROVED, agency),
            Triple(BookingChannel.PARTNER, ReservationStatus.CONFIRMED, agency),
        )

        rows.forEach { first ->
            rows.forEach { second ->
                val stop = env.stop()

                assertThat(insertDirectly(stop, first.first, first.second, first.third, groupOf(first))).isNull()
                assertThat(insertDirectly(stop, second.first, second.second, second.third, groupOf(second)))
                    .describedAs("$first 다음 $second")
                    .isEqualTo("23505")
            }
        }
    }

    @Test
    fun `끝난 예약이 있는 정류장에는 새 예약이 들어간다`() {
        val stop = env.stop()

        listOf(ReservationStatus.CANCELLED, ReservationStatus.REJECTED, ReservationStatus.EXPIRED, ReservationStatus.COMPLETED).forEach {
            assertThat(insertDirectly(stop, BookingChannel.PARTNER, it, UUID.randomUUID())).isNull()
        }

        assertThat(insertDirectly(stop, BookingChannel.MEMBER, ReservationStatus.PENDING, null)).isNull()
    }

    @Test
    fun `회원 예약의 확정과 회사, 회사 없는 파트너 부킹은 DB가 거절한다`() {
        val agency = UUID.randomUUID()
        val stop = env.stop()

        assertThat(insertDirectly(stop, BookingChannel.MEMBER, ReservationStatus.APPROVED, null)).isEqualTo("23514")
        assertThat(
            insertDirectly(stop, BookingChannel.MEMBER, ReservationStatus.CONFIRMED, null, insertGroupDirectly(agency)),
        ).isEqualTo("23514")
        assertThat(insertDirectly(stop, BookingChannel.MEMBER, ReservationStatus.PENDING, agency)).isEqualTo("23514")
        assertThat(insertDirectly(stop, BookingChannel.PARTNER, ReservationStatus.PENDING, null)).isEqualTo("23514")
        assertThat(env.savedOn(stop)).isEmpty()
    }
}
