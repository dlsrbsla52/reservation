package com.media.bus.reservation.booking.service

import com.media.bus.reservation.booking.dto.PartnerBookingSearchCondition
import com.media.bus.reservation.reservation.entity.enums.ReservationStatus
import com.media.bus.reservation.support.BookingTestEnv
import com.media.bus.reservation.support.confirmAll
import com.media.bus.reservation.support.confirmGroupIdOf
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.junit.jupiter.api.Timeout
import java.util.*

/** 부킹 관리 검색의 확정 그룹 조건. 되돌리거나 가부킹 취소한 부킹에도 옛 그룹 ID가 남으므로 상태가 확정인 것만 고른다 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@Timeout(60)
@DisplayName("확정 그룹으로 부킹 찾기")
class PartnerBookingConfirmGroupSearchSpecTest {

    private val env = BookingTestEnv.h2()

    private val admin = UUID.randomUUID()

    @AfterAll
    fun tearDown() = env.close()

    private fun searchIds(confirmGroupId: UUID, status: ReservationStatus? = null): List<UUID> = env.bookings.searchForAdmin(
        PartnerBookingSearchCondition(status, null, null, null, null, null, confirmGroupId, false),
        0,
        100,
    ).items.map { it.bookingId }

    @Test
    fun `확정 그룹으로 거르면 지금 그 그룹인 확정만 나오고 되돌리거나 가부킹 취소한 부킹은 옛 그룹이 남아도 빠진다`() {
        val company = UUID.randomUUID()
        val (kept, reverted, cancelled) = List(3) { env.bookApproved(company, env.stop()) }
        val groupId = env.confirmAll(kept, reverted, cancelled)
        env.bookings.revertConfirm(admin, reverted, "되돌리기")
        env.bookings.revertConfirm(admin, cancelled, "되돌리기")
        env.bookings.cancelApproval(admin, cancelled, "가부킹 취소")

        assertThat(listOf(reverted, cancelled).map { env.confirmGroupIdOf(it) }).containsOnly(groupId)
        assertThat(searchIds(groupId)).containsExactly(kept)
        assertThat(searchIds(groupId, ReservationStatus.APPROVED)).isEmpty()
        assertThat(searchIds(groupId, ReservationStatus.REJECTED)).isEmpty()
    }
}
