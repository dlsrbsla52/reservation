package com.media.bus.reservation.booking.service

import com.media.bus.reservation.booking.entity.enums.BookingAction
import com.media.bus.reservation.booking.entity.enums.BookingActorType
import com.media.bus.reservation.reservation.entity.enums.ReservationStatus
import com.media.bus.reservation.reservation.result.ReservationResult
import com.media.bus.reservation.support.*
import com.media.bus.reservation.support.InMemoryHoldGate.Mode
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.*
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.EnumSource
import java.time.OffsetDateTime
import java.time.temporal.ChronoUnit
import java.util.*

/** 가부킹 신청과 완료의 기한 변경(앞당기기, 미루기, 없애기) */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@Timeout(60)
@DisplayName("파트너 부킹 기한 변경")
class PartnerBookingHoldChangeSpecTest {

    private val env = BookingTestEnv.h2()

    private val admin = UUID.randomUUID()
    private val agency = UUID.randomUUID()

    @BeforeEach
    fun skipRedis() {
        env.redis.mode = Mode.DOWN
    }

    @AfterAll
    fun tearDown() = env.close()

    private fun now(): OffsetDateTime = OffsetDateTime.now(KST).truncatedTo(ChronoUnit.SECONDS)

    /** 가부킹 신청 또는 완료 상태의 부킹을 만든다 */
    private fun bookingIn(status: ReservationStatus): UUID =
        if (status == ReservationStatus.APPROVED) env.bookApproved(agency, env.stop()) else env.book(agency, env.stop())

    @ParameterizedTest
    @EnumSource(ReservationStatus::class, names = ["PENDING", "APPROVED"])
    fun `가부킹 신청과 완료는 기한을 정하고 앞당기고 미루고 없앨 수 있고 상태는 그대로다`(status: ReservationStatus) {
        val id = bookingIn(status)
        val historyBefore = env.historyOf(id).size
        val targets = listOf(now().plusDays(10), now().plusDays(3), now().plusDays(20), null)
        val saved = mutableListOf<OffsetDateTime?>()

        val changes = targets.map { target ->
            env.bookings.changeHold(admin, id, target).also { saved += env.saved(id).holdExpiresAt }
        }

        assertThat(saved.map { it?.toInstant() }).containsExactlyElementsOf(targets.map { it?.toInstant() })
        assertThat(env.saved(id).status).isEqualTo(status)
        val added = env.historyOf(id).drop(historyBefore)
        assertThat(added.map { it.action }).containsOnly(BookingAction.HOLD_CHANGED).hasSize(4)
        assertThat(added.map { it.fromStatus to it.toStatus }).containsOnly(status to status)
        assertThat(added.map { it.actorType to it.actorId }).containsOnly(BookingActorType.ADMIN to admin)
        assertThat(added.map { it.holdExpiresAt?.toInstant() }).containsExactlyElementsOf(targets.map { it?.toInstant() })
        assertThat(changes.flatMap { it.before.keys + it.after.keys }).containsOnly("holdExpiresAt")
        assertThat(changes.first().before["holdExpiresAt"]).isNull()
        assertThat(changes.last().after["holdExpiresAt"]).isNull()
        assertThat(changes.dropLast(1).map { it.after["holdExpiresAt"] }).doesNotContainNull()
    }

    @ParameterizedTest
    @EnumSource(ReservationStatus::class, names = ["PENDING", "APPROVED"])
    fun `기한 변경은 지금보다 앞선 시각이면 R0011이고 아무것도 바뀌지 않는다`(status: ReservationStatus) {
        val id = bookingIn(status)
        env.bookings.changeHold(admin, id, now().plusDays(5))

        listOf(now().minusSeconds(1), now().minusDays(1)).forEach { past ->
            env.assertRejectedWithoutChange(id, ReservationResult.RESERVATION_HOLD_INVALID_EXPIRY) {
                env.bookings.changeHold(admin, id, past)
            }
        }
    }

    @ParameterizedTest
    @EnumSource(ReservationStatus::class, names = ["PENDING", "APPROVED"])
    fun `기한을 없앤 부킹은 기한이 지났던 것이어도 스케줄러가 끝내지 않고 정류장을 계속 잡는다`(status: ReservationStatus) {
        val stop = env.stop()
        val id = if (status == ReservationStatus.APPROVED) env.bookApproved(agency, stop) else env.book(agency, stop)
        env.passHold(id)

        env.bookings.changeHold(admin, id, null)
        env.reservations.expireOverdueHolds()

        assertThat(env.saved(id).status).isEqualTo(status)
        assertThat(env.saved(id).holdExpiresAt).isNull()
        env.applyOne(UUID.randomUUID(), stop).assertFailed(ReservationResult.STOP_ALREADY_BOOKED)
        assertThat(env.savedOn(stop)).hasSize(1)
    }

    @Test
    fun `기한을 정한 만료 없던 부킹은 그 기한이 지나면 넘겨받을 수 있다`() {
        val stop = env.stop()
        val id = env.book(agency, stop)
        env.bookings.changeHold(admin, id, now().plusDays(1))
        env.passHold(id)

        env.applyOne(UUID.randomUUID(), stop).assertBooked()

        assertThat(env.saved(id).status).isEqualTo(ReservationStatus.EXPIRED)
    }
}
