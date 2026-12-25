package com.media.bus.reservation.reservation.service

import com.media.bus.common.result.Result
import com.media.bus.contract.entity.member.MemberType
import com.media.bus.contract.security.LoginSite
import com.media.bus.contract.security.MemberPrincipal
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

/** 만료 시각이 지난 회원 예약을 연장이나 상담 시작으로 되살릴 때 회원 한도를 다시 본다 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@Timeout(60)
@DisplayName("만료된 회원 예약을 되살릴 때의 한도")
class ReservationRevivalLimitSpecTest {

    private val limit = 2
    private val env = BookingTestEnv.h2(HoldProperties(maxActivePerMember = limit))

    @AfterAll
    fun tearDown() = env.close()

    private fun later(): OffsetDateTime = OffsetDateTime.now(KST).plusDays(10).truncatedTo(ChronoUnit.SECONDS)

    private fun principal(memberId: UUID) = MemberPrincipal(memberId, MemberType.MEMBER, true, emptySet(), LoginSite.USER)

    /** 만료 시각이 지났지만 아직 정리되지 않은 예약 */
    private fun overdue(memberId: UUID, status: ReservationStatus = ReservationStatus.PENDING): UUID =
        env.reserved(memberId, env.stop()).also {
            if (status == ReservationStatus.CONSULTING) startConsulting(it)

            env.passHold(it)
        }

    /** 유효한 선점을 [count]건 만든다 */
    private fun hold(memberId: UUID, count: Int = limit): List<UUID> = List(count) { env.reserved(memberId, env.stop()) }

    private fun startConsulting(id: UUID) = env.reservations.updateReservationStatus(id, ReservationStatus.CONSULTING, null)

    /** 거절되고 저장된 값과 상담 이력이 그대로인지 확인한다 */
    private fun assertRejectedAndKept(
        id: UUID,
        expected: Result,
        block: () -> Unit,
    ) {
        val consultations = env.consultationsOf(id)

        env.assertRejectedWithoutChange(id, expected, block)

        assertThat(env.consultationsOf(id)).containsExactlyInAnyOrderElementsOf(consultations)
    }

    @ParameterizedTest
    @EnumSource(ReservationStatus::class, names = ["PENDING", "CONSULTING"])
    fun `한도가 꽉 찼으면 만료된 예약의 연장은 R0009이고 상태와 만료 일시가 그대로다`(status: ReservationStatus) {
        val memberId = UUID.randomUUID()
        val id = overdue(memberId, status)
        hold(memberId)

        assertRejectedAndKept(id, ReservationResult.RESERVATION_LIMIT_EXCEEDED) { env.reservations.extendHold(id, later()) }

        assertThat(env.saved(id).status).isEqualTo(status)
    }

    @Test
    fun `한도가 꽉 찼으면 만료된 예약의 상담 시작은 R0009이고 상태와 만료 일시와 상담 이력이 그대로다`() {
        val memberId = UUID.randomUUID()
        val id = overdue(memberId)
        hold(memberId)

        assertRejectedAndKept(id, ReservationResult.RESERVATION_LIMIT_EXCEEDED) { startConsulting(id) }

        assertThat(env.saved(id).status).isEqualTo(ReservationStatus.PENDING)
    }

    @ParameterizedTest
    @EnumSource(ReservationStatus::class, names = ["PENDING", "CONSULTING"])
    fun `한도에 여유가 있으면 만료된 예약을 연장할 수 있다`(status: ReservationStatus) {
        val memberId = UUID.randomUUID()
        val id = overdue(memberId, status)
        hold(memberId, limit - 1)
        val target = later()

        env.reservations.extendHold(id, target)

        assertThat(env.saved(id).status).isEqualTo(status)
        assertThat(env.saved(id).holdExpiresAt).isAtSameInstantAs(target)
    }

    @Test
    fun `한도에 여유가 있으면 만료된 예약의 상담을 시작할 수 있고 만료 일시를 다시 정한다`() {
        val memberId = UUID.randomUUID()
        val id = overdue(memberId)
        hold(memberId, limit - 1)
        val from = OffsetDateTime.now(KST)

        startConsulting(id)

        assertThat(env.saved(id).status).isEqualTo(ReservationStatus.CONSULTING)
        assertSevenDaysLater(env.saved(id).holdExpiresAt, from, OffsetDateTime.now(KST))
        assertThat(env.consultationsOf(id)).containsExactlyInAnyOrder(ReservationStatus.PENDING, ReservationStatus.CONSULTING)
    }

    @Test
    fun `다른 회원의 선점과 만료된 다른 예약은 세지 않고 되살린 예약은 다음부터 센다`() {
        val memberId = UUID.randomUUID()
        val first = overdue(memberId)
        val second = overdue(memberId)
        hold(memberId, limit - 1)
        hold(UUID.randomUUID())

        env.reservations.extendHold(first, later())

        assertThat(env.saved(first).holdExpiresAt).isAfter(OffsetDateTime.now(KST))
        assertRejectedAndKept(second, ReservationResult.RESERVATION_LIMIT_EXCEEDED) { env.reservations.extendHold(second, later()) }
    }

    @Test
    fun `만료되지 않은 예약은 한도가 꽉 찼어도 연장하고 상담을 시작할 수 있다`() {
        val (extended, consulted) = hold(UUID.randomUUID())
        val target = later()

        env.reservations.extendHold(extended, target)
        startConsulting(consulted)

        assertThat(env.saved(extended).holdExpiresAt).isAtSameInstantAs(target)
        assertThat(env.saved(consulted).status).isEqualTo(ReservationStatus.CONSULTING)
    }

    @Test
    fun `만료되지 않은 예약은 선점이 한도를 넘었어도 연장하고 상담을 시작할 수 있다`() {
        val memberId = UUID.randomUUID()
        val id = overdue(memberId)
        val consulted = hold(memberId).first()
        env.setHoldExpiresAt(id, OffsetDateTime.now(KST).plusDays(1))
        val target = later()

        env.reservations.extendHold(id, target)
        startConsulting(consulted)

        assertThat(env.saved(id).holdExpiresAt).isAtSameInstantAs(target)
        assertThat(env.saved(consulted).status).isEqualTo(ReservationStatus.CONSULTING)
    }

    @Test
    fun `만료된 예약의 반려와 취소는 한도가 꽉 차 있어도 된다`() {
        val memberId = UUID.randomUUID()
        val rejected = overdue(memberId)
        val cancelled = overdue(memberId)
        hold(memberId)

        env.reservations.updateReservationStatus(rejected, ReservationStatus.REJECTED, null)
        env.reservations.cancelReservation(principal(memberId), cancelled)

        assertThat(env.saved(rejected).status).isEqualTo(ReservationStatus.REJECTED)
        assertThat(env.saved(cancelled).status).isEqualTo(ReservationStatus.CANCELLED)
    }

    @Test
    fun `한도가 꽉 찼어도 지금보다 이른 만료 일시로 연장하면 R0011이다`() {
        val memberId = UUID.randomUUID()
        val id = overdue(memberId)
        hold(memberId)

        assertRejectedAndKept(id, ReservationResult.RESERVATION_HOLD_INVALID_EXPIRY) {
            env.reservations.extendHold(id, OffsetDateTime.now(KST).minusSeconds(1))
        }
    }

    @Test
    fun `한도가 꽉 찼어도 이미 끝난 예약의 연장은 R0010이고 상담 시작은 R0006이다`() {
        val memberId = UUID.randomUUID()
        val expired = overdue(memberId).also { env.reservations.expireOverdueHolds() }
        val rejected = overdue(memberId).also { env.reservations.updateReservationStatus(it, ReservationStatus.REJECTED, null) }
        val cancelled = overdue(memberId).also { env.reservations.cancelReservation(principal(memberId), it) }
        hold(memberId)

        listOf(expired, rejected, cancelled).forEach { id ->
            assertRejectedAndKept(id, ReservationResult.RESERVATION_HOLD_NOT_EXTENDABLE) { env.reservations.extendHold(id, later()) }
            assertRejectedAndKept(id, ReservationResult.RESERVATION_INVALID_STATE_TRANSITION) { startConsulting(id) }
        }

        assertThat(listOf(expired, rejected, cancelled).map { env.saved(it).status })
            .containsExactly(ReservationStatus.EXPIRED, ReservationStatus.REJECTED, ReservationStatus.CANCELLED)
    }

    @Test
    fun `한도가 꽉 찼어도 만료된 예약의 허용되지 않는 상태 전이는 R0006이다`() {
        val memberId = UUID.randomUUID()
        val pending = overdue(memberId)
        val consulting = overdue(memberId, ReservationStatus.CONSULTING)
        hold(memberId)

        assertRejectedAndKept(pending, ReservationResult.RESERVATION_INVALID_STATE_TRANSITION) {
            env.reservations.updateReservationStatus(pending, ReservationStatus.COMPLETED, null)
        }
        assertRejectedAndKept(consulting, ReservationResult.RESERVATION_INVALID_STATE_TRANSITION) { startConsulting(consulting) }
    }
}
