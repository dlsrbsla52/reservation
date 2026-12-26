package com.media.bus.reservation.booking.service

import com.media.bus.reservation.booking.dto.BookingBoardRow
import com.media.bus.reservation.booking.dto.BookingBoardStatus
import com.media.bus.reservation.booking.dto.SlotState
import com.media.bus.reservation.reservation.entity.enums.ReservationStatus
import com.media.bus.reservation.reservation.hold.HoldProperties
import com.media.bus.reservation.reservation.result.ReservationResult
import com.media.bus.reservation.support.*
import com.media.bus.reservation.support.InMemoryHoldGate.Mode
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.*
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.EnumSource
import java.util.*

/** 확정된 부킹은 만료 없이 정류장을 잡는다: 정류장 상태, 현황판, 한도, 다시 잡기, 회원 예약, 만료 정리 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@Timeout(60)
@DisplayName("확정된 파트너 부킹의 정류장 점유")
class PartnerBookingConfirmedHoldSpecTest {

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
    fun `확정된 부킹의 정류장은 정류장 상태에서 잡힘이고 우리 회사면 만료 없는 우리 부킹이다`() {
        val stop = env.stop()
        val id = env.bookConfirmed(agency, stop)

        assertThat(env.bookings.findSlotStates(listOf(stop.id), startDate, agency)[stop.id])
            .isEqualTo(SlotState.Ours(id, ReservationStatus.CONFIRMED, null))
        assertThat(env.bookings.findSlotStates(listOf(stop.id), startDate, agency, 12)[stop.id])
            .isEqualTo(SlotState.Ours(id, ReservationStatus.CONFIRMED, null))
        assertThat(env.bookings.findSlotStates(listOf(stop.id), startDate, UUID.randomUUID())[stop.id]).isEqualTo(SlotState.Booked)
        assertThat(env.bookings.findSlotStates(listOf(stop.id), startDate.plusYears(1), UUID.randomUUID(), 1)[stop.id])
            .isEqualTo(SlotState.Booked)
    }

    @Test
    fun `확정된 부킹은 현황판에 나온다`() {
        val keyword = "확정점유${UUID.randomUUID().toString().take(8)}"
        val ours = env.stop("$keyword 우리")
        val others = env.stop("$keyword 남")
        env.bookConfirmed(agency, ours)
        env.bookConfirmed(UUID.randomUUID(), others)

        val page = env.bookings.findBoard(keyword, agency, 0, 20)

        assertThat(page.items).containsExactlyInAnyOrder(
            BookingBoardRow(ours.id, ours.arsNo, ours.stopName, true, BookingBoardStatus.CONFIRMED, startDate.plusDays(29)),
            BookingBoardRow(others.id, others.arsNo, others.stopName, false, BookingBoardStatus.CONFIRMED, startDate.plusDays(29)),
        )
    }

    @Test
    fun `확정된 부킹은 한도에 들어가고 확정 종료일이 지나도 빠지지 않는다`() {
        val company = UUID.randomUUID()
        val confirmed = limited.bookConfirmed(company, limited.stop())
        limited.book(company, limited.stop())
        limited.confirmGroupIdOf(confirmed)?.let { limited.setGroupPeriod(it, today().minusDays(30), today().minusDays(1)) }

        limited.applyOne(company, limited.stop()).assertFailed(ReservationResult.RESERVATION_LIMIT_EXCEEDED)

        assertThat(limited.bookings.findQuota(company).used).isEqualTo(2)
    }

    @ParameterizedTest
    @EnumSource(Mode::class, names = ["NORMAL", "DOWN"])
    fun `확정된 정류장은 남이 신청하면 R0016이고 우리 회사는 R0003이며 회원이 예약하면 R0007이다`(mode: Mode) {
        env.redis.mode = mode
        val stop = env.stop()
        val id = env.bookConfirmed(agency, stop)

        env.applyOne(UUID.randomUUID(), stop).assertFailed(ReservationResult.STOP_ALREADY_BOOKED)
        env.applyOne(agency, stop).assertFailed(ReservationResult.RESERVATION_ALREADY_EXISTS)
        assertThat(env.reserve(UUID.randomUUID(), stop).errorCode).isEqualTo(ReservationResult.STOP_ALREADY_HELD.code)

        assertThat(env.savedOn(stop).map { it.id to it.status }).containsExactly(id to ReservationStatus.CONFIRMED)
    }

    @Test
    fun `만료 정리는 확정된 부킹을 건드리지 않고 다른 지난 부킹은 끝낸다`() {
        val confirmed = env.bookConfirmed(agency, env.stop())
        val overdue = env.book(agency, env.stop()).also { env.passHold(it) }

        env.reservations.expireOverdueHolds()

        assertThat(env.saved(confirmed).status).isEqualTo(ReservationStatus.CONFIRMED)
        assertThat(env.saved(confirmed).holdExpiresAt).isNull()
        assertThat(env.historyOf(confirmed)).hasSize(3)
        assertThat(env.saved(overdue).status).isEqualTo(ReservationStatus.EXPIRED)
    }
}
