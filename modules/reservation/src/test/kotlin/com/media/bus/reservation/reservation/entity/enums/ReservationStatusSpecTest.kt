package com.media.bus.reservation.reservation.entity.enums

import com.media.bus.reservation.reservation.entity.enums.BookingChannel.MEMBER
import com.media.bus.reservation.reservation.entity.enums.BookingChannel.PARTNER
import com.media.bus.reservation.reservation.entity.enums.ReservationStatus.APPROVED
import com.media.bus.reservation.reservation.entity.enums.ReservationStatus.CANCELLED
import com.media.bus.reservation.reservation.entity.enums.ReservationStatus.COMPLETED
import com.media.bus.reservation.reservation.entity.enums.ReservationStatus.CONSULTING
import com.media.bus.reservation.reservation.entity.enums.ReservationStatus.EXPIRED
import com.media.bus.reservation.reservation.entity.enums.ReservationStatus.PENDING
import com.media.bus.reservation.reservation.entity.enums.ReservationStatus.REJECTED
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

/** 부킹 확정이 더해진 뒤의 선점 상태와 경로별 전이 */
@DisplayName("경로별 예약 상태 전이")
class ReservationStatusSpecTest {

    private fun ReservationStatus.targets(channel: BookingChannel): List<ReservationStatus> =
        ReservationStatus.entries.filter { canTransitionTo(it, channel) }

    @Test
    fun `부킹 확정도 정류장을 잠그는 상태다`() {
        assertThat(ReservationStatus.HOLDING).containsExactlyInAnyOrder(PENDING, CONSULTING, APPROVED)
    }

    @Test
    fun `파트너의 승인 대기는 승인 반려 취소 만료로만 바뀐다`() {
        assertThat(PENDING.targets(PARTNER)).containsExactlyInAnyOrder(APPROVED, REJECTED, CANCELLED, EXPIRED)
    }

    @Test
    fun `파트너의 부킹 확정은 확정 취소와 만료로 바뀌고 앞 단계나 신청 취소로는 바뀌지 않는다`() {
        assertThat(APPROVED.targets(PARTNER)).contains(REJECTED, EXPIRED).doesNotContain(PENDING, CONSULTING, CANCELLED, APPROVED)
    }

    @Test
    fun `파트너 부킹은 상담 중이 될 수 없다`() {
        assertThat(ReservationStatus.entries.filter { it.canTransitionTo(CONSULTING, PARTNER) }).isEmpty()
    }

    @Test
    fun `끝난 파트너 부킹은 어떤 상태로도 바뀌지 않는다`() {
        assertThat(listOf(COMPLETED, CANCELLED, REJECTED, EXPIRED).flatMap { it.targets(PARTNER) }).isEmpty()
    }

    @Test
    fun `회원 예약은 부킹 확정이 될 수 없고 확정에서 바뀌지도 않는다`() {
        assertThat(ReservationStatus.entries.filter { it.canTransitionTo(APPROVED, MEMBER) }).isEmpty()
        assertThat(APPROVED.targets(MEMBER)).isEmpty()
    }
}
