package com.media.bus.reservation.booking.service

import com.media.bus.reservation.booking.entity.enums.BookingAction
import com.media.bus.reservation.booking.entity.enums.BookingActorType
import com.media.bus.reservation.reservation.entity.enums.ReservationStatus
import com.media.bus.reservation.support.*
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.*
import java.util.*

/** 만료 시각이 지난 예약·부킹이 정리될 때 이력이 남는 곳. 신청한 쪽이 아니라 만료되는 쪽의 경로로 정한다 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@Timeout(60)
@DisplayName("부킹 만료 이력")
class PartnerBookingExpirySpecTest {

    private val env = BookingTestEnv.h2()

    private val agency = UUID.randomUUID()

    @BeforeEach
    fun skipRedis() {
        env.redis.mode = InMemoryHoldGate.Mode.DOWN
    }

    @AfterAll
    fun tearDown() = env.close()

    /** 파트너 부킹의 만료는 부킹 이력에 시스템이 한 일로 한 줄만 남는다 */
    private fun assertPartnerExpired(id: UUID, from: ReservationStatus = ReservationStatus.PENDING) {
        assertThat(env.saved(id).status).isEqualTo(ReservationStatus.EXPIRED)
        assertThat(env.saved(id).holdExpiresAt).isNull()
        val expired = env.historyOf(id).filter { it.action == BookingAction.EXPIRED }.single()
        assertThat(expired).isEqualTo(env.historyOf(id).last())
        assertThat(expired.fromStatus to expired.toStatus).isEqualTo(from to ReservationStatus.EXPIRED)
        assertThat(expired.actorType).isEqualTo(BookingActorType.SYSTEM)
        assertThat(expired.actorId).isNull()
        assertThat(env.consultationsOf(id)).isEmpty()
    }

    /** 회원 예약의 만료는 상담 이력에만 남는다 */
    private fun assertMemberExpired(id: UUID) {
        assertThat(env.saved(id).status).isEqualTo(ReservationStatus.EXPIRED)
        assertThat(env.consultationsOf(id)).containsExactly(ReservationStatus.PENDING, ReservationStatus.EXPIRED)
        assertThat(env.historyOf(id)).isEmpty()
    }

    @Test
    fun `만료된 파트너 부킹을 회원이 넘겨받으면 만료는 부킹 이력에 남는다`() {
        val stop = env.stop()
        val overdue = env.book(agency, stop).also { env.passHold(it) }

        val reservationId = env.reserved(UUID.randomUUID(), stop)

        assertPartnerExpired(overdue)
        assertThat(env.consultationsOf(reservationId)).containsExactly(ReservationStatus.PENDING)
        assertThat(env.historyOf(reservationId)).isEmpty()
    }

    @Test
    fun `만료된 회원 예약을 파트너가 넘겨받으면 만료는 상담 이력에 남는다`() {
        val stop = env.stop()
        val overdue = env.reserved(UUID.randomUUID(), stop).also { env.passHold(it) }

        val bookingId = env.book(agency, stop)

        assertMemberExpired(overdue)
        assertThat(env.historyOf(bookingId).map { it.action }).containsExactly(BookingAction.REQUESTED)
        assertThat(env.consultationsOf(bookingId)).isEmpty()
    }

    @Test
    fun `만료된 파트너 부킹은 다른 회사도 우리 회사도 넘겨받는다`() {
        val byOther = env.stop()
        val byOurs = env.stop()
        val overdue = listOf(byOther, byOurs).map { stop -> env.book(agency, stop).also { env.passHold(it) } }

        env.applyOne(UUID.randomUUID(), byOther).assertBooked()
        env.applyOne(agency, byOurs).assertBooked()

        overdue.forEach { assertPartnerExpired(it) }
        assertThat(env.savedOn(byOther) + env.savedOn(byOurs)).hasSize(4)
    }

    @Test
    fun `스케줄러는 경로마다 제자리에 만료를 남기고 기한이 남은 것은 건드리지 않는다`() {
        val pending = env.book(agency, env.stop())
        val approved = env.bookApproved(agency, env.stop())
        val member = env.reserved(UUID.randomUUID(), env.stop())
        val live = env.book(agency, env.stop())
        listOf(pending, approved, member).forEach { env.passHold(it) }

        val expired = env.reservations.expireOverdueHolds()

        assertThat(expired).isEqualTo(3)
        assertPartnerExpired(pending)
        assertPartnerExpired(approved, from = ReservationStatus.APPROVED)
        assertMemberExpired(member)
        assertThat(env.saved(live).status).isEqualTo(ReservationStatus.PENDING)
        assertThat(env.historyOf(live)).hasSize(1)
    }

    @Test
    fun `스케줄러가 다시 돌아도 만료 이력은 늘지 않는다`() {
        val id = env.book(agency, env.stop()).also { env.passHold(it) }

        env.reservations.expireOverdueHolds()
        env.reservations.expireOverdueHolds()

        assertPartnerExpired(id)
    }
}
