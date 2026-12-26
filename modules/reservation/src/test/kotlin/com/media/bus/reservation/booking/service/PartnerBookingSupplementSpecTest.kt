package com.media.bus.reservation.booking.service

import com.media.bus.reservation.booking.dto.BookingBoardRow
import com.media.bus.reservation.booking.dto.BookingBoardStatus
import com.media.bus.reservation.booking.dto.SlotState
import com.media.bus.reservation.booking.entity.enums.BookingAction
import com.media.bus.reservation.booking.entity.enums.BookingActorType
import com.media.bus.reservation.reservation.dto.request.AdminReservationSearchCondition
import com.media.bus.reservation.reservation.dto.response.StopInfo
import com.media.bus.reservation.reservation.entity.enums.ReservationStatus
import com.media.bus.reservation.reservation.hold.HoldProperties
import com.media.bus.reservation.reservation.result.ReservationResult
import com.media.bus.reservation.support.*
import com.media.bus.reservation.support.InMemoryHoldGate.Mode
import io.mockk.clearMocks
import io.mockk.verify
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.*
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.EnumSource
import java.util.*

/** 앞선 자체 리뷰에서 빠졌던 경우: 관리자 예약 목록, 상담 중 예약, 만료된 가부킹 완료, Redis 재시도, 한도 순서 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@Timeout(60)
@DisplayName("파트너 부킹 보강")
class PartnerBookingSupplementSpecTest {

    private val env = BookingTestEnv.h2()

    private val limited = BookingTestEnv.h2(HoldProperties(maxActivePerAgency = 2))

    private val agency = UUID.randomUUID()
    private val startDate = today().plusDays(30)

    @BeforeEach
    fun resetRedis() = listOf(env, limited).forEach {
        it.redis.mode = Mode.NORMAL
        it.redis.blockNext(0)
    }

    @AfterAll
    fun tearDown() = listOf(env, limited).forEach { it.close() }

    @Test
    fun `관리자 예약 목록에는 가부킹 신청과 신청 취소된 파트너 부킹도 나오지 않는다`() {
        val pendingStop = env.stop()
        val cancelledStop = env.stop()
        val pending = env.book(agency, pendingStop)
        val cancelled = env.book(agency, cancelledStop).also { env.bookings.cancel(agency, UUID.randomUUID(), it) }
        val reservation = env.reserved(UUID.randomUUID(), env.stop())
        val search = { status: ReservationStatus?, stopId: UUID? ->
            env.reservations.searchAdminReservations(AdminReservationSearchCondition(status = status, stopId = stopId), 0, 100)
        }

        val all = search(null, null).items.map { it.reservationId }

        assertThat(all).contains(reservation).doesNotContain(pending, cancelled)
        assertThat(search(ReservationStatus.PENDING, null).items.map { it.reservationId }).contains(reservation).doesNotContain(pending)
        assertThat(search(ReservationStatus.CANCELLED, null).items.map { it.reservationId }).doesNotContain(cancelled)
        assertThat(listOf(pendingStop, cancelledStop).map { search(null, it.id).totalCnt }).containsOnly(0L)
    }

    @Test
    fun `상담 중인 회원 예약은 현황판과 정류장 상태에서 잡힘으로 나온다`() {
        val keyword = "상담${UUID.randomUUID().toString().take(8)}"
        val stop = env.stop("$keyword 정류장")
        env.reservations.updateReservationStatus(env.reserved(UUID.randomUUID(), stop), ReservationStatus.CONSULTING, null)

        val board = env.bookings.findBoard(keyword, agency, 0, 20)
        val state = env.bookings.findSlotStates(listOf(stop.id), startDate, agency)[stop.id]

        assertThat(board.items)
            .containsExactly(BookingBoardRow(stop.id, stop.arsNo, stop.stopName, false, BookingBoardStatus.PENDING, null))
        assertThat(state).isEqualTo(SlotState.Booked)
    }

    /** 만료된 가부킹 완료 부킹을 넘겨받는 쪽 */
    enum class Taker {
        OTHER_AGENCY,
        SAME_AGENCY,
        MEMBER,
    }

    @ParameterizedTest
    @EnumSource(Taker::class)
    fun `만료 시각이 지난 가부킹 완료 부킹은 넘겨받을 수 있고 만료는 부킹 이력에 시스템이 한 일로 남는다`(taker: Taker) {
        env.redis.mode = Mode.DOWN
        val stop = env.stop()
        val approved = env.bookApproved(agency, stop).also { env.passHold(it) }

        when (taker) {
            Taker.OTHER_AGENCY -> env.applyOne(UUID.randomUUID(), stop).assertBooked()
            Taker.SAME_AGENCY -> env.applyOne(agency, stop).assertBooked()
            Taker.MEMBER -> assertThat(env.reserve(UUID.randomUUID(), stop).errorCode).isNull()
        }

        val saved = env.saved(approved)
        assertThat(saved.status).isEqualTo(ReservationStatus.EXPIRED)
        assertThat(saved.holdExpiresAt).isNull()
        val last = env.historyOf(approved).last()
        assertThat(last.action).isEqualTo(BookingAction.EXPIRED)
        assertThat(last.fromStatus to last.toStatus).isEqualTo(ReservationStatus.APPROVED to ReservationStatus.EXPIRED)
        assertThat(last.actorType to last.actorId).isEqualTo(BookingActorType.SYSTEM to null)
        assertThat(env.historyOf(approved).filter { it.action == BookingAction.EXPIRED }).hasSize(1)
        assertThat(env.consultationsOf(approved)).isEmpty()
        assertThat(env.savedOn(stop).map { it.status }).containsExactlyInAnyOrder(ReservationStatus.EXPIRED, ReservationStatus.PENDING)
    }

    /** 정류장을 먼저 잡고 있는 쪽과 그때 파트너가 받는 코드 */
    enum class Holder(
        val expected: ReservationResult,
    ) {
        OTHER_AGENCY(ReservationResult.STOP_ALREADY_BOOKED),
        OTHER_AGENCY_APPROVED(ReservationResult.STOP_ALREADY_BOOKED),
        SAME_AGENCY(ReservationResult.RESERVATION_ALREADY_EXISTS),
        MEMBER(ReservationResult.STOP_ALREADY_BOOKED),
    }

    private fun hold(holder: Holder, stop: StopInfo) {
        when (holder) {
            Holder.OTHER_AGENCY -> env.book(UUID.randomUUID(), stop)
            Holder.OTHER_AGENCY_APPROVED -> env.bookApproved(UUID.randomUUID(), stop)
            Holder.SAME_AGENCY -> env.book(agency, stop)
            Holder.MEMBER -> env.reserved(UUID.randomUUID(), stop)
        }
    }

    @ParameterizedTest
    @EnumSource(Holder::class)
    fun `부킹이 이미 있으면 Redis 잠금을 한 번만 시도하고 다시 시도하지 않고 끝난다`(holder: Holder) {
        val stop = env.stop()
        hold(holder, stop)
        env.redis.mode = Mode.BLOCKED
        clearMocks(env.redis.gate, answers = false, recordedCalls = true, childMocks = false, verificationMarks = true, exclusionRules = false)

        env.applyOne(agency, stop).assertFailed(holder.expected)

        verify(exactly = 1) { env.redis.gate.tryEnter(stop.id, any()) }
        assertThat(env.savedOn(stop)).hasSize(1)
    }

    @ParameterizedTest
    @EnumSource(Holder::class, names = ["OTHER_AGENCY", "OTHER_AGENCY_APPROVED", "MEMBER"])
    fun `한도를 넘으면 남이 잡은 정류장이어도 R0009가 먼저 나온다`(holder: Holder) {
        val company = UUID.randomUUID()
        repeat(2) { limited.book(company, limited.stop()) }
        val stop = limited.stop()

        when (holder) {
            Holder.MEMBER -> limited.reserved(UUID.randomUUID(), stop)
            Holder.OTHER_AGENCY_APPROVED -> limited.bookApproved(UUID.randomUUID(), stop)
            else -> limited.book(UUID.randomUUID(), stop)
        }

        limited.redis.mode = Mode.DOWN

        limited.applyOne(company, stop, startDate).assertFailed(ReservationResult.RESERVATION_LIMIT_EXCEEDED)

        assertThat(limited.savedOn(stop)).hasSize(1)
        assertThat(limited.savedBy(company)).hasSize(2)
    }
}
