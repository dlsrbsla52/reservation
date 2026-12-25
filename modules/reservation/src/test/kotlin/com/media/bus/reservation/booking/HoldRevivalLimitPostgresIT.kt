package com.media.bus.reservation.booking

import com.media.bus.common.exceptions.BusinessException
import com.media.bus.reservation.reservation.entity.ReservationTable
import com.media.bus.reservation.reservation.entity.enums.BookingChannel
import com.media.bus.reservation.reservation.entity.enums.ReservationStatus
import com.media.bus.reservation.reservation.hold.HoldProperties
import com.media.bus.reservation.reservation.result.ReservationResult
import com.media.bus.reservation.slot.BookingLockKey
import com.media.bus.reservation.support.*
import com.media.bus.reservation.support.InMemoryHoldGate.Mode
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
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.EnumSource
import java.time.OffsetDateTime
import java.util.*

/** 만료된 선점을 동시에 되살려도 한도를 넘지 않고 교착이 없는지 본다 (실제 PostgreSQL 필요, 기본 비활성) */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@EnabledIfEnvironmentVariable(named = "RESERVATION_IT_JDBC_URL", matches = ".+")
@Timeout(120)
@DisplayName("만료된 선점 되살리기의 PostgreSQL 동시성 검증")
class HoldRevivalLimitPostgresIT {

    private val limit = 3
    private val rounds = 10
    private val limitExceeded = ReservationResult.RESERVATION_LIMIT_EXCEEDED.code
    private val inProgress = ReservationResult.RESERVATION_IN_PROGRESS.code

    private lateinit var postgres: PostgresIt
    private lateinit var env: BookingTestEnv

    @BeforeAll
    fun setUp() {
        postgres = PostgresIt("reservation_it_hold_revival")
        env = BookingTestEnv(postgres.dataSource(), HoldProperties(maxActivePerMember = limit, maxActivePerAgency = limit))
        env.redis.mode = Mode.DOWN
    }

    @AfterAll
    fun tearDown() {
        postgres.close()
        env.close()
    }

    private fun later(): OffsetDateTime = OffsetDateTime.now(KST).plusDays(10)

    private fun overdueReservation(memberId: UUID): UUID = env.reserved(memberId, env.stop()).also { env.passHold(it) }

    private fun overdueBooking(agencyId: UUID): UUID = env.book(agencyId, env.stop()).also { env.passHold(it) }

    private fun extend(id: UUID): () -> String? = { codeOf { env.reservations.extendHold(id, later()) } }

    private fun startConsulting(id: UUID): () -> String? =
        { codeOf { env.reservations.updateReservationStatus(id, ReservationStatus.CONSULTING, null) } }

    private fun approve(id: UUID): () -> String? = { codeOf { env.bookings.approve(UUID.randomUUID(), id, null) } }

    private fun removeHoldLimit(id: UUID): () -> String? = { codeOf { env.bookings.changeHold(UUID.randomUUID(), id, null) } }

    /** 성공하면 null, 업무 거절이면 그 코드다. 그 밖의 예외는 그대로 던진다 */
    private fun codeOf(block: () -> Any): String? = try {
        block()
        null
    } catch (e: BusinessException) {
        e.result.code
    }

    /** 회원이 지금 잡고 있는 선점 수 */
    private fun activeCountOf(memberId: UUID): Int = env.tx {
        val now = OffsetDateTime.now(KST)

        ReservationTable.selectAll()
            .where { ReservationTable.memberId eq memberId }
            .map { it[ReservationTable.status] to it[ReservationTable.holdExpiresAt] }
            .count { (status, expiresAt) -> status.holdsSlot && (expiresAt == null || expiresAt.isAfter(now)) }
    }

    private fun raceCodes(vararg tasks: () -> String?): List<String?> = race(tasks.toList()).map { it.getOrThrow() }

    /** 한 건만 성공하고 나머지는 한도 초과나 처리 중으로 거절됐는지 확인한다 */
    private fun assertOnlyOneRevived(codes: List<String?>) {
        assertThat(codes.count { it == null }).describedAs(codes.toString()).isEqualTo(1)
        assertThat(codes.filterNotNull()).isSubsetOf(limitExceeded, inProgress)
    }

    @Test
    fun `한도 여유가 1이면 같은 회원의 만료된 예약 여러 건을 동시에 연장해도 하나만 되살아난다`() {
        repeat(rounds) {
            val memberId = UUID.randomUUID()
            val overdue = List(4) { overdueReservation(memberId) }
            repeat(limit - 1) { env.reserved(memberId, env.stop()) }

            val codes = raceCodes(*overdue.map(::extend).toTypedArray())

            assertOnlyOneRevived(codes)
            assertThat(activeCountOf(memberId)).isEqualTo(limit)
        }
    }

    @Test
    fun `한도 여유가 1이면 연장과 상담 시작이 겹쳐도 하나만 되살아난다`() {
        repeat(rounds) {
            val memberId = UUID.randomUUID()
            val overdue = List(4) { overdueReservation(memberId) }
            repeat(limit - 1) { env.reserved(memberId, env.stop()) }

            val codes = raceCodes(extend(overdue[0]), startConsulting(overdue[1]), extend(overdue[2]), startConsulting(overdue[3]))

            assertOnlyOneRevived(codes)
            assertThat(activeCountOf(memberId)).isEqualTo(limit)
        }
    }

    @Test
    fun `한도 여유가 1이면 같은 회사의 만료된 신청 여러 건을 동시에 승인해도 하나만 승인된다`() {
        repeat(rounds) {
            val agency = UUID.randomUUID()
            val overdue = List(4) { overdueBooking(agency) }
            repeat(limit - 1) { env.book(agency, env.stop()) }

            val codes = raceCodes(*overdue.map(::approve).toTypedArray())

            assertOnlyOneRevived(codes)
            assertThat(overdue.map { env.saved(it).status }.count { it == ReservationStatus.APPROVED }).isEqualTo(1)
            assertThat(env.bookings.findQuota(agency).used).isEqualTo(limit.toLong())
        }
    }

    @Test
    fun `한도 여유가 1이면 승인과 기한 없애기가 겹쳐도 하나만 되살아난다`() {
        repeat(rounds) {
            val agency = UUID.randomUUID()
            val overdue = List(4) { overdueBooking(agency) }
            repeat(limit - 1) { env.book(agency, env.stop()) }

            val codes = raceCodes(approve(overdue[0]), removeHoldLimit(overdue[1]), approve(overdue[2]), removeHoldLimit(overdue[3]))

            assertOnlyOneRevived(codes)
            assertThat(env.bookings.findQuota(agency).used).isEqualTo(limit.toLong())
        }
    }

    @Test
    fun `회원 예약을 되살리는 것과 새 신청이 겹쳐도 한도를 넘지 않는다`() {
        repeat(rounds) {
            val memberId = UUID.randomUUID()
            val overdue = overdueReservation(memberId)
            repeat(limit - 1) { env.reserved(memberId, env.stop()) }
            val next = env.stop()

            val codes = raceCodes(extend(overdue), { env.reserve(memberId, next).errorCode })

            assertOnlyOneRevived(codes)
            assertThat(activeCountOf(memberId)).isEqualTo(limit)
        }
    }

    @Test
    fun `파트너 승인과 같은 회사의 새 신청이 겹쳐도 한도를 넘지 않는다`() {
        repeat(rounds) {
            val agency = UUID.randomUUID()
            val overdue = overdueBooking(agency)
            repeat(limit - 1) { env.book(agency, env.stop()) }
            val next = env.stop()

            val codes = raceCodes(approve(overdue), { env.applyOne(agency, next).errorCode })

            assertOnlyOneRevived(codes)
            assertThat(env.bookings.findQuota(agency).used).isEqualTo(limit.toLong())
        }
    }

    @Test
    fun `만료된 예약의 연장과 같은 정류장의 새 신청이 겹쳐도 교착 없이 하나만 정류장을 잡는다`() {
        repeat(rounds) {
            val memberId = UUID.randomUUID()
            val stop = env.stop()
            val overdue = env.reserved(memberId, stop).also { env.passHold(it) }
            repeat(limit - 1) { env.reserved(memberId, env.stop()) }

            val codes = raceCodes(extend(overdue), { env.reserve(memberId, stop).errorCode })

            assertThat(codes.count { it == null }).describedAs(codes.toString()).isEqualTo(1)
            assertThat(codes.filterNotNull()).isSubsetOf(
                limitExceeded,
                inProgress,
                ReservationResult.RESERVATION_HOLD_NOT_EXTENDABLE.code,
                ReservationResult.RESERVATION_ALREADY_EXISTS.code,
            )
            assertThat(env.savedOn(stop).count { it.status.holdsSlot }).isEqualTo(1)
            assertThat(activeCountOf(memberId)).isEqualTo(limit)
        }
    }

    @Test
    fun `회원 잠금 행이 없는 옛 예약도 만료 뒤 연장하고 상담을 시작할 수 있다`() {
        val (extended, consulted) = List(2) { env.insertOldReservation(env.stop()).also { env.passHold(it) } }
        val lockRows = listOf(extended, consulted).map { env.lockRowCount(BookingLockKey.member(env.saved(it).memberId)) }

        val codes = listOf(extend(extended)(), startConsulting(consulted)())

        assertThat(lockRows).containsOnly(0L)
        assertThat(codes).containsOnlyNulls()
        assertThat(env.saved(extended).holdExpiresAt).isAfter(OffsetDateTime.now(KST))
        assertThat(env.saved(consulted).status).isEqualTo(ReservationStatus.CONSULTING)
        assertThat(env.saved(consulted).holdExpiresAt).isAfter(OffsetDateTime.now(KST))
    }

    @ParameterizedTest
    @EnumSource(ReservationStatus::class, names = ["PENDING", "APPROVED"])
    fun `거래처 잠금 행이 없는 옛 부킹도 만료 뒤 기한을 없애고 승인할 수 있다`(status: ReservationStatus) {
        val id = env.insertBooking(env.stop(), status, BookingChannel.PARTNER).also { env.passHold(it) }
        val lockRows = env.lockRowCount(BookingLockKey.agency(checkNotNull(env.saved(id).agencyId)))

        val code = if (status == ReservationStatus.PENDING) approve(id)() else removeHoldLimit(id)()

        assertThat(lockRows).isZero()
        assertThat(code).isNull()
        assertThat(env.saved(id).status).isEqualTo(ReservationStatus.APPROVED)
        assertThat(env.saved(id).holdExpiresAt).isNull()
    }
}
