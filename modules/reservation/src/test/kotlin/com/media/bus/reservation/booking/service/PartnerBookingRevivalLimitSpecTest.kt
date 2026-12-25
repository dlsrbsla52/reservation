package com.media.bus.reservation.booking.service

import com.media.bus.reservation.booking.entity.enums.BookingAction
import com.media.bus.reservation.reservation.entity.enums.ReservationStatus
import com.media.bus.reservation.reservation.hold.HoldProperties
import com.media.bus.reservation.reservation.result.ReservationResult
import com.media.bus.reservation.support.*
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.junit.jupiter.api.Timeout
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.EnumSource
import java.time.OffsetDateTime
import java.time.temporal.ChronoUnit
import java.util.*

/** 만료 시각이 지난 파트너 부킹을 승인이나 기한 변경으로 되살릴 때 거래처 한도를 다시 본다 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@Timeout(60)
@DisplayName("만료된 파트너 부킹을 되살릴 때의 한도")
class PartnerBookingRevivalLimitSpecTest {

    private val limit = 2
    private val env = BookingTestEnv.h2(HoldProperties(maxActivePerAgency = limit))
    private val admin = UUID.randomUUID()

    @AfterAll
    fun tearDown() = env.close()

    private fun later(): OffsetDateTime = OffsetDateTime.now(KST).plusDays(10).truncatedTo(ChronoUnit.SECONDS)

    /** 만료 시각이 지났지만 아직 정리되지 않은 부킹 */
    private fun overdue(agencyId: UUID, status: ReservationStatus = ReservationStatus.PENDING): UUID =
        env.book(agencyId, env.stop()).also {
            if (status == ReservationStatus.APPROVED) env.approveAll(it)

            env.passHold(it)
        }

    /** 만료 없는 유효한 부킹을 [count]건 만든다 */
    private fun hold(agencyId: UUID, count: Int = limit): List<UUID> = List(count) { env.book(agencyId, env.stop()) }

    @Test
    fun `한도가 꽉 찼으면 만료된 신청의 승인은 R0009이고 값과 이력이 그대로다`() {
        val agency = UUID.randomUUID()
        val id = overdue(agency)
        hold(agency)

        env.assertRejectedWithoutChange(id, ReservationResult.RESERVATION_LIMIT_EXCEEDED) { env.bookings.approve(admin, id, null) }

        assertThat(env.saved(id).status).isEqualTo(ReservationStatus.PENDING)
    }

    @ParameterizedTest
    @EnumSource(ReservationStatus::class, names = ["PENDING", "APPROVED"])
    fun `한도가 꽉 찼으면 만료된 부킹의 기한을 미루거나 없앨 수 없고 값과 이력이 그대로다`(status: ReservationStatus) {
        val agency = UUID.randomUUID()
        val id = overdue(agency, status)
        hold(agency)

        listOf(later(), null).forEach { target ->
            env.assertRejectedWithoutChange(id, ReservationResult.RESERVATION_LIMIT_EXCEEDED) {
                env.bookings.changeHold(admin, id, target)
            }
        }

        assertThat(env.saved(id).status).isEqualTo(status)
    }

    @Test
    fun `한도에 여유가 있으면 만료된 신청을 승인할 수 있다`() {
        val agency = UUID.randomUUID()
        val id = overdue(agency)
        hold(agency, limit - 1)

        env.bookings.approve(admin, id, null)

        assertThat(env.saved(id).status).isEqualTo(ReservationStatus.APPROVED)
        assertThat(env.saved(id).holdExpiresAt).isNull()
        assertThat(env.historyOf(id).map { it.action }).containsExactly(BookingAction.REQUESTED, BookingAction.APPROVED)
        assertThat(env.bookings.findQuota(agency).used).isEqualTo(limit.toLong())
    }

    @ParameterizedTest
    @EnumSource(ReservationStatus::class, names = ["PENDING", "APPROVED"])
    fun `한도에 여유가 있으면 만료된 부킹의 기한을 미루거나 없앨 수 있다`(status: ReservationStatus) {
        listOf(later(), null).forEach { target ->
            val agency = UUID.randomUUID()
            val id = overdue(agency, status)
            hold(agency, limit - 1)

            env.bookings.changeHold(admin, id, target)

            assertThat(env.saved(id).status).isEqualTo(status)
            assertThat(env.saved(id).holdExpiresAt?.toInstant()).isEqualTo(target?.toInstant())
            assertThat(env.historyOf(id).last().action).isEqualTo(BookingAction.HOLD_CHANGED)
        }
    }

    @Test
    fun `다른 회사의 부킹과 만료된 다른 부킹은 세지 않고 되살린 부킹은 다음부터 센다`() {
        val agency = UUID.randomUUID()
        val first = overdue(agency)
        val second = overdue(agency)
        hold(agency, limit - 1)
        hold(UUID.randomUUID())

        env.bookings.approve(admin, first, null)

        assertThat(env.saved(first).status).isEqualTo(ReservationStatus.APPROVED)
        env.assertRejectedWithoutChange(second, ReservationResult.RESERVATION_LIMIT_EXCEEDED) { env.bookings.approve(admin, second, null) }
    }

    @Test
    fun `만료되지 않은 부킹은 한도가 꽉 찼어도 승인하고 기한을 바꿀 수 있다`() {
        val (unlimited, dated) = hold(UUID.randomUUID())
        val target = later()

        env.bookings.changeHold(admin, dated, target)
        listOf(unlimited, dated).forEach { env.bookings.approve(admin, it, null) }
        env.bookings.changeHold(admin, unlimited, target)
        env.bookings.changeHold(admin, dated, null)

        assertThat(listOf(unlimited, dated).map { env.saved(it).status }).containsOnly(ReservationStatus.APPROVED)
        assertThat(env.saved(unlimited).holdExpiresAt).isAtSameInstantAs(target)
        assertThat(env.saved(dated).holdExpiresAt).isNull()
    }

    @Test
    fun `만료되지 않은 부킹은 선점이 한도를 넘었어도 승인하고 기한을 바꿀 수 있다`() {
        val agency = UUID.randomUUID()
        val id = overdue(agency)
        hold(agency)
        env.setHoldExpiresAt(id, OffsetDateTime.now(KST).plusDays(1))
        val target = later()

        env.bookings.changeHold(admin, id, target)
        val changed = env.saved(id)
        env.bookings.approve(admin, id, null)

        assertThat(changed.holdExpiresAt).isAtSameInstantAs(target)
        assertThat(env.saved(id).status).isEqualTo(ReservationStatus.APPROVED)
        assertThat(env.bookings.findQuota(agency).used).isEqualTo(limit + 1L)
    }

    @Test
    fun `만료된 부킹의 반려와 가부킹 취소와 신청 취소는 한도가 꽉 차 있어도 된다`() {
        val agency = UUID.randomUUID()
        val rejected = overdue(agency)
        val approvalCancelled = overdue(agency, ReservationStatus.APPROVED)
        val cancelled = overdue(agency)
        hold(agency)

        env.bookings.reject(admin, rejected, "반려 사유")
        env.bookings.cancelApproval(admin, approvalCancelled, "취소 사유")
        env.bookings.cancel(agency, UUID.randomUUID(), cancelled)

        assertThat(listOf(rejected, approvalCancelled, cancelled).map { env.saved(it).status })
            .containsExactly(ReservationStatus.REJECTED, ReservationStatus.REJECTED, ReservationStatus.CANCELLED)
    }

    @ParameterizedTest
    @EnumSource(ReservationStatus::class, names = ["PENDING", "APPROVED"])
    fun `한도가 꽉 찼어도 만료된 부킹의 기한을 지금보다 이르게 바꾸면 R0011이다`(status: ReservationStatus) {
        val agency = UUID.randomUUID()
        val id = overdue(agency, status)
        hold(agency)

        env.assertRejectedWithoutChange(id, ReservationResult.RESERVATION_HOLD_INVALID_EXPIRY) {
            env.bookings.changeHold(admin, id, OffsetDateTime.now(KST).minusSeconds(1))
        }
    }

    @Test
    fun `한도가 꽉 찼어도 받지 않는 상태의 승인과 기한 변경은 R0006이다`() {
        val agency = UUID.randomUUID()
        val approved = overdue(agency, ReservationStatus.APPROVED)
        val rejected = overdue(agency).also { env.bookings.reject(admin, it, "반려 사유") }
        hold(agency)

        listOf(approved, rejected).forEach { id ->
            env.assertRejectedWithoutChange(id, ReservationResult.RESERVATION_INVALID_STATE_TRANSITION) {
                env.bookings.approve(admin, id, null)
            }
        }
        env.assertRejectedWithoutChange(rejected, ReservationResult.RESERVATION_INVALID_STATE_TRANSITION) {
            env.bookings.changeHold(admin, rejected, later())
        }
    }
}
