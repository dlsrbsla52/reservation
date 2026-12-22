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

/** 승인, 반려, 가부킹 취소, 기한 변경, 파트너 취소의 조건과 이력 */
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
            ReservationStatus.APPROVED -> env.approveAll(id, adminId = admin)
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
    fun `승인하면 가부킹 완료가 되고 신청 때의 만료는 버리고 그때 설정으로 다시 정하며 이력에 사유가 남는다`() {
        val id = bookingIn(ReservationStatus.PENDING)
        env.setHoldExpiresAt(id, OffsetDateTime.now(KST).plusDays(1))

        val groupId = env.approveAll(id, reason = "구역 확인함", adminId = admin)

        val saved = env.saved(id)
        assertThat(saved.status).isEqualTo(ReservationStatus.APPROVED)
        assertThat(saved.holdExpiresAt).isNull()
        assertThat(env.approvalGroupIdOf(id)).isEqualTo(groupId)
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
                null,
            ),
        )
        assertThat(env.historyOf(id).last().holdExpiresAt).isNull()
    }

    @Test
    fun `승인 사유는 비워 둘 수 있다`() {
        val id = bookingIn(ReservationStatus.PENDING)

        env.approveAll(id, adminId = admin)

        assertThat(env.historyOf(id).last().action).isEqualTo(BookingAction.APPROVED)
        assertThat(env.historyOf(id).last().reason).isNull()
    }

    @ParameterizedTest
    @EnumSource(ReservationStatus::class, names = ["APPROVED", "REJECTED", "CANCELLED", "EXPIRED"])
    fun `승인 대기가 아니면 승인도 반려도 R0006이다`(status: ReservationStatus) {
        val id = bookingIn(status)

        val result = env.unchangedAfter(id) { env.bookings.approve(admin, env.approvalOf(id)) }

        assertThat(result.failedCodes()).containsExactly(id to ReservationResult.RESERVATION_INVALID_STATE_TRANSITION.code)
        env.assertRejectedWithoutChange(id, ReservationResult.RESERVATION_INVALID_STATE_TRANSITION) {
            env.bookings.reject(admin, id, "반려")
        }
    }

    @ParameterizedTest
    @EnumSource(ReservationStatus::class, names = ["PENDING", "REJECTED", "CANCELLED", "EXPIRED"])
    fun `가부킹 완료가 아니면 가부킹 취소는 R0006이다`(status: ReservationStatus) {
        val id = bookingIn(status)

        env.assertRejectedWithoutChange(id, ReservationResult.RESERVATION_INVALID_STATE_TRANSITION) {
            env.bookings.cancelApproval(admin, id, "가부킹 취소")
        }
    }

    @ParameterizedTest
    @EnumSource(ReservationStatus::class, names = ["REJECTED", "CANCELLED", "EXPIRED"])
    fun `끝난 부킹은 기한 변경도 R0006이다`(status: ReservationStatus) {
        val id = bookingIn(status)

        env.assertRejectedWithoutChange(id, ReservationResult.RESERVATION_INVALID_STATE_TRANSITION) {
            env.bookings.changeHold(admin, id, OffsetDateTime.now(KST).plusDays(20))
        }
    }

    @Test
    fun `승인은 넣은 기간과 겹치는 계약만 막고 기간이 끝난 뒤에 시작하는 계약은 막지 않는다`() {
        val end = startDate.plusDays(9)
        val blockedStop = env.stop()
        val blocked = env.book(agency, blockedStop, startDate = startDate)
        env.insertContract(blockedStop, startDate.kst(), startDate.plusDays(1).kst())
        val laterStop = env.stop()
        val later = env.book(agency, laterStop, startDate = startDate)
        env.insertContract(laterStop, end.plusDays(1).kst(), end.plusDays(30).kst())
        val freeStop = env.stop()
        val free = env.book(agency, freeStop, startDate = startDate)
        env.insertContract(freeStop, today().minusDays(10).kst(), startDate.kst())

        val result = env.unchangedAfter(blocked) { env.bookings.approve(admin, env.approvalOf(blocked, start = startDate, end = end)) }
        env.approveAll(later, start = startDate, end = end)
        env.approveAll(free, start = startDate, end = end)

        assertThat(result.failedCodes()).containsExactly(blocked to ReservationResult.STOP_UNDER_CONTRACT.code)
        assertThat(listOf(later, free).map { env.saved(it).status }).containsOnly(ReservationStatus.APPROVED)
    }

    @Test
    fun `희망 시작일이 지났어도 승인은 넣은 기간으로 계약을 본다`() {
        val blockedStop = env.stop()
        val blocked = env.book(agency, blockedStop).also { env.setDesiredStartDate(it, today().minusDays(3)) }
        env.insertContract(blockedStop, today().kst(), today().plusDays(30).kst())
        val freeStop = env.stop()
        val free = env.book(agency, freeStop).also { env.setDesiredStartDate(it, today().minusDays(3)) }
        env.insertContract(freeStop, today().minusDays(10).kst(), today().kst())

        val result = env.unchangedAfter(blocked) { env.bookings.approve(admin, env.approvalOf(blocked, start = today())) }
        env.approveAll(free, start = today())

        assertThat(result.failedCodes()).containsExactly(blocked to ReservationResult.STOP_UNDER_CONTRACT.code)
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
    fun `가부킹 취소하면 반려 상태가 되고 이력은 가부킹 취소로 남는다`() {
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
    fun `기한 변경은 만료 일시만 바꾸고 이력에 새 만료 일시가 남는다`() {
        val id = bookingIn(ReservationStatus.APPROVED)
        val extended = OffsetDateTime.now(KST).plusDays(20).truncatedTo(ChronoUnit.SECONDS)

        val change = env.bookings.changeHold(admin, id, extended)

        assertThat(env.saved(id).status).isEqualTo(ReservationStatus.APPROVED)
        assertThat(env.saved(id).holdExpiresAt?.toInstant()).isEqualTo(extended.toInstant())
        assertThat(env.historyOf(id)).hasSize(3)
        assertLastHistory(
            id,
            SavedHistory(
                BookingAction.HOLD_CHANGED,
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
    fun `기한 변경은 지금보다 뒤면 지금 만료 일시보다 앞으로도 같게도 뒤로도 된다`() {
        val id = bookingIn(ReservationStatus.APPROVED)
        val current = OffsetDateTime.now(KST).plusDays(2).truncatedTo(ChronoUnit.SECONDS)
        env.setHoldExpiresAt(id, current)

        val changed = listOf(current.minusSeconds(1), current.minusSeconds(1), current.plusSeconds(1)).map { at ->
            env.bookings.changeHold(admin, id, at)
            env.saved(id).holdExpiresAt?.toInstant()
        }

        assertThat(changed).containsExactly(
            current.minusSeconds(1).toInstant(),
            current.minusSeconds(1).toInstant(),
            current.plusSeconds(1).toInstant(),
        )
        assertThat(env.saved(id).status).isEqualTo(ReservationStatus.APPROVED)
    }

    @Test
    fun `만료 시각이 지난 부킹을 지금보다 앞선 때로 기한 변경할 수 없다`() {
        val id = bookingIn(ReservationStatus.APPROVED)
        env.setHoldExpiresAt(id, OffsetDateTime.now(KST).minusHours(1))

        env.assertRejectedWithoutChange(id, ReservationResult.RESERVATION_HOLD_INVALID_EXPIRY) {
            env.bookings.changeHold(admin, id, OffsetDateTime.now(KST).minusMinutes(30))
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
            { env.bookings.reject(admin, it, "반려") },
            { env.bookings.cancelApproval(admin, it, "가부킹 취소") },
            { env.bookings.changeHold(admin, it, OffsetDateTime.now(KST).plusDays(20)) },
        )
        val unknown = UUID.randomUUID()
        val approval = { id: UUID -> env.bookings.approve(admin, env.approvalOf(id)) }

        calls.forEach { call ->
            env.assertRejectedWithoutChange(reservationId, ReservationResult.BOOKING_NOT_FOUND) { call(reservationId) }
            assertNotFound { call(UUID.randomUUID()) }
        }
        assertThat(env.unchangedAfter(reservationId) { approval(reservationId) }.failedCodes())
            .containsExactly(reservationId to ReservationResult.BOOKING_NOT_FOUND.code)
        assertThat(approval(unknown).failedCodes()).containsExactly(unknown to ReservationResult.BOOKING_NOT_FOUND.code)
        assertThat(env.consultationsOf(reservationId)).containsExactly(ReservationStatus.PENDING)
    }

    private fun assertNotFound(block: () -> Unit) {
        val expected: Result = ReservationResult.BOOKING_NOT_FOUND
        assertRejected(expected, block)
    }

    @Test
    fun `신청부터 가부킹 취소까지 동작마다 이력이 한 줄씩 순서대로 쌓인다`() {
        val id = bookingIn(ReservationStatus.APPROVED)

        env.bookings.changeHold(admin, id, OffsetDateTime.now(KST).plusDays(20))
        env.bookings.changeHold(admin, id, OffsetDateTime.now(KST).plusDays(30))
        env.bookings.cancelApproval(admin, id, "가부킹 취소")

        assertThat(env.historyOf(id).map { it.action }).containsExactly(
            BookingAction.REQUESTED,
            BookingAction.APPROVED,
            BookingAction.HOLD_CHANGED,
            BookingAction.HOLD_CHANGED,
            BookingAction.APPROVAL_CANCELLED,
        )
        assertThat(env.consultationsOf(id)).isEmpty()
        assertThat(env.saved(id).channel).isEqualTo(BookingChannel.PARTNER)
    }
}
