package com.media.bus.reservation.reservation.entity.enums

import com.media.bus.reservation.booking.entity.enums.BookingAction
import com.media.bus.reservation.reservation.entity.enums.ReservationStatus.APPROVED
import com.media.bus.reservation.reservation.entity.enums.ReservationStatus.CANCELLED
import com.media.bus.reservation.reservation.entity.enums.ReservationStatus.COMPLETED
import com.media.bus.reservation.reservation.entity.enums.ReservationStatus.CONFIRMED
import com.media.bus.reservation.reservation.entity.enums.ReservationStatus.CONSULTING
import com.media.bus.reservation.reservation.entity.enums.ReservationStatus.EXPIRED
import com.media.bus.reservation.reservation.entity.enums.ReservationStatus.PENDING
import com.media.bus.reservation.reservation.entity.enums.ReservationStatus.REJECTED
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

/** 가부킹 완료와 확정이 더해진 뒤의 선점 상태와 경로별 전이. 회원은 ReservationStatus가, 파트너는 BookingAction이 정한다 */
@DisplayName("경로별 예약 상태 전이")
class ReservationStatusSpecTest {

    private fun ReservationStatus.memberTargets(): List<ReservationStatus> = ReservationStatus.entries.filter { canTransitionTo(it) }

    private fun ReservationStatus.partnerTargets(): List<ReservationStatus> =
        BookingAction.entries.filter { this in it.from }.mapNotNull { it.to }.distinct()

    @Test
    fun `가부킹 완료와 확정도 정류장을 잠그는 상태다`() {
        assertThat(ReservationStatus.HOLDING).containsExactlyInAnyOrder(PENDING, CONSULTING, APPROVED, CONFIRMED)
    }

    @Test
    fun `파트너의 가부킹 완료는 확정이 되고 확정은 가부킹 완료로 되돌아가며 취소 반려 만료로는 바뀌지 않는다`() {
        assertThat(APPROVED.partnerTargets()).contains(CONFIRMED)
        assertThat(CONFIRMED.partnerTargets()).contains(APPROVED).doesNotContain(PENDING, CONSULTING, CANCELLED, REJECTED, EXPIRED)
    }

    @Test
    fun `파트너의 승인 대기는 승인 반려 취소 만료로만 바뀐다`() {
        assertThat(PENDING.partnerTargets()).containsExactlyInAnyOrder(APPROVED, REJECTED, CANCELLED, EXPIRED)
    }

    @Test
    fun `파트너의 부킹 확정은 확정 취소와 만료로 바뀌고 앞 단계나 신청 취소로는 바뀌지 않는다`() {
        assertThat(APPROVED.partnerTargets()).contains(REJECTED, EXPIRED).doesNotContain(PENDING, CONSULTING, CANCELLED, APPROVED)
    }

    @Test
    fun `파트너 부킹은 상담 중이 될 수 없다`() {
        assertThat(BookingAction.entries.map { it.to }).doesNotContain(CONSULTING)
    }

    @Test
    fun `끝난 파트너 부킹은 어떤 상태로도 바뀌지 않는다`() {
        assertThat(listOf(COMPLETED, CANCELLED, REJECTED, EXPIRED).flatMap { it.partnerTargets() }).isEmpty()
    }

    @Test
    fun `회원 예약은 가부킹 완료와 확정이 될 수 없고 그 상태에서 바뀌지도 않는다`() {
        assertThat(ReservationStatus.entries.filter { it.canTransitionTo(APPROVED) || it.canTransitionTo(CONFIRMED) }).isEmpty()
        assertThat(APPROVED.memberTargets() + CONFIRMED.memberTargets()).isEmpty()
    }
}
