package com.media.bus.reservation.booking.service

import com.media.bus.common.result.Result
import com.media.bus.reservation.booking.entity.enums.BookingAction
import com.media.bus.reservation.booking.entity.enums.BookingActorType
import com.media.bus.reservation.reservation.entity.enums.BookingChannel
import com.media.bus.reservation.reservation.entity.enums.ReservationStatus
import com.media.bus.reservation.reservation.result.ReservationResult
import com.media.bus.reservation.support.*
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.*
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.EnumSource
import java.time.OffsetDateTime
import java.time.temporal.ChronoUnit
import java.util.*

/** 승인, 반려, 확정 취소, 연장, 파트너 취소의 조건과 이력 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@Timeout(60)
@DisplayName("파트너 부킹 처리")
class PartnerBookingDecisionSpecTest {

    private val env = BookingTestEnv.h2()

    private val admin = UUID.randomUUID()
    private val agency = UUID.randomUUID()
    private val startDate = today().plusDays(30)

    @AfterAll
    fun tearDown() = env.close()

    /** 정해진 상태까지 진행한 부킹을 만든다 */
    private fun bookingIn(status: ReservationStatus): UUID {
        val id = env.book(agency, env.stop())

        when (status) {
            ReservationStatus.APPROVED -> env.bookings.approve(admin, id, null)
            ReservationStatus.REJECTED -> env.bookings.reject(admin, id, "반려")
            ReservationStatus.CANCELLED -> env.bookings.cancel(agency, UUID.randomUUID(), id)
            ReservationStatus.EXPIRED -> {
                env.passHold(id)
                env.reservations.expireOverdueHolds()
            }
            else -> Unit
        }

        assertThat(env.saved(id).status).isEqualTo(status)

        return id
    }

    private fun assertLastHistory(id: UUID, expected: SavedHistory) {
        val last = env.historyOf(id).last()
        assertThat(last.copy(holdExpiresAt = null)).isEqualTo(expected.copy(holdExpiresAt = null))
        expected.holdExpiresAt?.let { assertThat(last.holdExpiresAt?.toInstant()).isEqualTo(it.toInstant()) }
    }

    @Test
    fun `승인하면 확정되고 승인한 때부터 7일을 다시 세며 이력에 사유가 남는다`() {
        val id = bookingIn(ReservationStatus.PENDING)
        env.setHoldExpiresAt(id, OffsetDateTime.now(KST).plusDays(1))
        val before = OffsetDateTime.now(KST)

        val change = env.bookings.approve(admin, id, "구역 확인함")

        val saved = env.saved(id)
        assertThat(saved.status).isEqualTo(ReservationStatus.APPROVED)
        assertSevenDaysLater(saved.holdExpiresAt, before, OffsetDateTime.now(KST))
        assertThat(env.historyOf(id)).hasSize(2)
        assertLastHistory(
            id,
            SavedHistory(
                BookingAction.APPROVED,
                ReservationStatus.PENDING,
                ReservationStatus.APPROVED,
                BookingActorType.ADMIN,
                admin,
                "구역 확인함",
                saved.holdExpiresAt,
            ),
        )
        assertThat(change.before.keys).containsExactlyInAnyOrder("status", "holdExpiresAt")
        assertThat(change.after.keys).containsExactlyInAnyOrder("status", "holdExpiresAt")
        assertThat(change.before["status"] to change.after["status"]).isEqualTo("PENDING" to "APPROVED")
        assertThat(change.before["holdExpiresAt"]).isNotEqualTo(change.after["holdExpiresAt"])
    }

    @Test
    fun `승인 사유는 비워 둘 수 있다`() {
        val id = bookingIn(ReservationStatus.PENDING)

        env.bookings.approve(admin, id, null)

        assertThat(env.historyOf(id).last().action).isEqualTo(BookingAction.APPROVED)
        assertThat(env.historyOf(id).last().reason).isNull()
    }

    @ParameterizedTest
    @EnumSource(ReservationStatus::class, names = ["APPROVED", "REJECTED", "CANCELLED", "EXPIRED"])
    fun `승인 대기가 아니면 승인도 반려도 R0006이다`(status: ReservationStatus) {
        val id = bookingIn(status)

        env.assertRejectedWithoutChange(id, ReservationResult.RESERVATION_INVALID_STATE_TRANSITION) {
            env.bookings.approve(admin, id, null)
        }
        env.assertRejectedWithoutChange(id, ReservationResult.RESERVATION_INVALID_STATE_TRANSITION) {
            env.bookings.reject(admin, id, "반려")
        }
    }

    @ParameterizedTest
    @EnumSource(ReservationStatus::class, names = ["PENDING", "REJECTED", "CANCELLED", "EXPIRED"])
    fun `부킹 확정이 아니면 확정 취소도 연장도 R0006이다`(status: ReservationStatus) {
        val id = bookingIn(status)

        env.assertRejectedWithoutChange(id, ReservationResult.RESERVATION_INVALID_STATE_TRANSITION) {
            env.bookings.cancelApproval(admin, id, "확정 취소")
        }
        env.assertRejectedWithoutChange(id, ReservationResult.RESERVATION_INVALID_STATE_TRANSITION) {
            env.bookings.extend(admin, id, OffsetDateTime.now(KST).plusDays(20))
        }
    }

    @Test
    fun `희망 시작일이 앞날이면 희망 시작일 뒤에 끝나는 계약만 승인을 막는다`() {
        val blockedStop = env.stop()
        val blocked = env.book(agency, blockedStop, startDate = startDate)
        env.insertContract(blockedStop, startDate.kst(), startDate.plusDays(1).kst())
        val laterStop = env.stop()
        val later = env.book(agency, laterStop, startDate = startDate)
        env.insertContract(laterStop, startDate.plusDays(1).kst(), startDate.plusDays(30).kst())
        val freeStop = env.stop()
        val free = env.book(agency, freeStop, startDate = startDate)
        env.insertContract(freeStop, today().minusDays(10).kst(), startDate.kst())

        env.assertRejectedWithoutChange(blocked, ReservationResult.STOP_UNDER_CONTRACT) { env.bookings.approve(admin, blocked, null) }
        env.assertRejectedWithoutChange(later, ReservationResult.STOP_UNDER_CONTRACT) { env.bookings.approve(admin, later, null) }
        env.bookings.approve(admin, free, null)

        assertThat(env.saved(free).status).isEqualTo(ReservationStatus.APPROVED)
    }

    @Test
    fun `희망 시작일이 지났으면 오늘의 계약이 승인을 막는다`() {
        val blockedStop = env.stop()
        val blocked = env.book(agency, blockedStop).also { env.setDesiredStartDate(it, today().minusDays(3)) }
        env.insertContract(blockedStop, today().kst(), today().plusDays(30).kst())
        val freeStop = env.stop()
        val free = env.book(agency, freeStop).also { env.setDesiredStartDate(it, today().minusDays(3)) }
        env.insertContract(freeStop, today().minusDays(10).kst(), today().kst())

        env.assertRejectedWithoutChange(blocked, ReservationResult.STOP_UNDER_CONTRACT) { env.bookings.approve(admin, blocked, null) }
        env.bookings.approve(admin, free, null)

        assertThat(env.saved(free).status).isEqualTo(ReservationStatus.APPROVED)
    }

    @Test
    fun `반려하면 만료 일시가 비고 이력에 사유가 남는다`() {
        val id = bookingIn(ReservationStatus.PENDING)

        val change = env.bookings.reject(admin, id, "이미 협의 중인 정류장")

        assertThat(env.saved(id).status).isEqualTo(ReservationStatus.REJECTED)
        assertThat(env.saved(id).holdExpiresAt).isNull()
        assertThat(env.historyOf(id)).hasSize(2)
        assertLastHistory(
            id,
            SavedHistory(
                BookingAction.REJECTED,
                ReservationStatus.PENDING,
                ReservationStatus.REJECTED,
                BookingActorType.ADMIN,
                admin,
                "이미 협의 중인 정류장",
                null,
            ),
        )
        assertThat(change.before["status"] to change.after["status"]).isEqualTo("PENDING" to "REJECTED")
    }

    @Test
    fun `확정 취소하면 반려 상태가 되고 이력은 확정 취소로 남는다`() {
        val id = bookingIn(ReservationStatus.APPROVED)

        val change = env.bookings.cancelApproval(admin, id, "입금 안 됨")

        assertThat(env.saved(id).status).isEqualTo(ReservationStatus.REJECTED)
        assertThat(env.saved(id).holdExpiresAt).isNull()
        assertThat(env.historyOf(id)).hasSize(3)
        assertLastHistory(
            id,
            SavedHistory(
                BookingAction.APPROVAL_CANCELLED,
                ReservationStatus.APPROVED,
                ReservationStatus.REJECTED,
                BookingActorType.ADMIN,
                admin,
                "입금 안 됨",
                null,
            ),
        )
        assertThat(change.before["status"] to change.after["status"]).isEqualTo("APPROVED" to "REJECTED")
    }

    @Test
    fun `연장하면 만료 일시만 바뀌고 이력에 새 만료 일시가 남는다`() {
        val id = bookingIn(ReservationStatus.APPROVED)
        val extended = OffsetDateTime.now(KST).plusDays(20).truncatedTo(ChronoUnit.SECONDS)

        val change = env.bookings.extend(admin, id, extended)

        assertThat(env.saved(id).status).isEqualTo(ReservationStatus.APPROVED)
        assertThat(env.saved(id).holdExpiresAt?.toInstant()).isEqualTo(extended.toInstant())
        assertThat(env.historyOf(id)).hasSize(3)
        assertLastHistory(
            id,
            SavedHistory(
                BookingAction.EXTENDED,
                ReservationStatus.APPROVED,
                ReservationStatus.APPROVED,
                BookingActorType.ADMIN,
                admin,
                null,
                extended,
            ),
        )
        assertThat(change.before.keys).containsExactly("holdExpiresAt")
        assertThat(change.after.keys).containsExactly("holdExpiresAt")
    }

    @Test
    fun `연장은 지금 만료 일시보다 뒤로만 된다`() {
        val id = bookingIn(ReservationStatus.APPROVED)
        val current = OffsetDateTime.now(KST).plusDays(2).truncatedTo(ChronoUnit.SECONDS)
        env.setHoldExpiresAt(id, current)

        env.assertRejectedWithoutChange(id, ReservationResult.RESERVATION_HOLD_INVALID_EXPIRY) {
            env.bookings.extend(admin, id, current.minusSeconds(1))
        }
        env.assertRejectedWithoutChange(id, ReservationResult.RESERVATION_HOLD_INVALID_EXPIRY) {
            env.bookings.extend(admin, id, current)
        }
        env.bookings.extend(admin, id, current.plusSeconds(1))

        assertThat(env.saved(id).holdExpiresAt?.toInstant()).isEqualTo(current.plusSeconds(1).toInstant())
    }

    @Test
    fun `만료 시각이 지난 부킹을 지금보다 앞선 때로 연장할 수 없다`() {
        val id = bookingIn(ReservationStatus.APPROVED)
        env.setHoldExpiresAt(id, OffsetDateTime.now(KST).minusHours(1))

        env.assertRejectedWithoutChange(id, ReservationResult.RESERVATION_HOLD_INVALID_EXPIRY) {
            env.bookings.extend(admin, id, OffsetDateTime.now(KST).minusMinutes(30))
        }
    }

    @Test
    fun `동료가 신청한 승인 대기 부킹도 취소할 수 있고 취소한 계정이 이력에 남는다`() {
        val colleague = UUID.randomUUID()
        val id = env.book(agency, env.stop(), requesterId = UUID.randomUUID())

        env.bookings.cancel(agency, colleague, id)

        assertThat(env.saved(id).status).isEqualTo(ReservationStatus.CANCELLED)
        assertThat(env.saved(id).holdExpiresAt).isNull()
        assertThat(env.historyOf(id)).hasSize(2)
        assertLastHistory(
            id,
            SavedHistory(
                BookingAction.CANCELLED,
                ReservationStatus.PENDING,
                ReservationStatus.CANCELLED,
                BookingActorType.PARTNER,
                colleague,
                null,
                null,
            ),
        )
    }

    @ParameterizedTest
    @EnumSource(ReservationStatus::class, names = ["APPROVED", "REJECTED", "CANCELLED", "EXPIRED"])
    fun `승인 대기가 아닌 부킹을 파트너가 취소하면 R0004다`(status: ReservationStatus) {
        val id = bookingIn(status)

        env.assertRejectedWithoutChange(id, ReservationResult.RESERVATION_NOT_CANCELLABLE) {
            env.bookings.cancel(agency, UUID.randomUUID(), id)
        }
    }

    @Test
    fun `다른 회사 부킹은 상태와 상관없이 없는 부킹으로 답한다`() {
        val pending = bookingIn(ReservationStatus.PENDING)
        val approved = bookingIn(ReservationStatus.APPROVED)

        listOf(pending, approved).forEach { id ->
            env.assertRejectedWithoutChange(id, ReservationResult.BOOKING_NOT_FOUND) {
                env.bookings.cancel(UUID.randomUUID(), UUID.randomUUID(), id)
            }
        }
    }

    @Test
    fun `회원 예약과 없는 번호는 파트너도 관리자도 부킹으로 처리할 수 없다`() {
        val memberId = UUID.randomUUID()
        val reservationId = env.reserved(memberId, env.stop())
        val calls: List<(UUID) -> Unit> = listOf(
            { env.bookings.cancel(agency, memberId, it) },
            { env.bookings.approve(admin, it, null) },
            { env.bookings.reject(admin, it, "반려") },
            { env.bookings.cancelApproval(admin, it, "확정 취소") },
            { env.bookings.extend(admin, it, OffsetDateTime.now(KST).plusDays(20)) },
        )

        calls.forEach { call ->
            env.assertRejectedWithoutChange(reservationId, ReservationResult.BOOKING_NOT_FOUND) { call(reservationId) }
            assertNotFound { call(UUID.randomUUID()) }
        }
        assertThat(env.consultationsOf(reservationId)).containsExactly(ReservationStatus.PENDING)
    }

    private fun assertNotFound(block: () -> Unit) {
        val expected: Result = ReservationResult.BOOKING_NOT_FOUND
        assertRejected(expected, block)
    }

    @Test
    fun `신청부터 확정 취소까지 동작마다 이력이 한 줄씩 순서대로 쌓인다`() {
        val id = bookingIn(ReservationStatus.APPROVED)

        env.bookings.extend(admin, id, OffsetDateTime.now(KST).plusDays(20))
        env.bookings.extend(admin, id, OffsetDateTime.now(KST).plusDays(30))
        env.bookings.cancelApproval(admin, id, "확정 취소")

        assertThat(env.historyOf(id).map { it.action }).containsExactly(
            BookingAction.REQUESTED,
            BookingAction.APPROVED,
            BookingAction.EXTENDED,
            BookingAction.EXTENDED,
            BookingAction.APPROVAL_CANCELLED,
        )
        assertThat(env.consultationsOf(id)).isEmpty()
        assertThat(env.saved(id).channel).isEqualTo(BookingChannel.PARTNER)
    }
}
