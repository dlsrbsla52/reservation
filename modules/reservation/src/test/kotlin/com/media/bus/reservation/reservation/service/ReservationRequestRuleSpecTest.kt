package com.media.bus.reservation.reservation.service

import com.media.bus.common.result.type.CommonResult
import com.media.bus.contract.entity.member.MemberType
import com.media.bus.contract.security.LoginSite
import com.media.bus.contract.security.MemberPrincipal
import com.media.bus.reservation.contract.entity.enums.PaymentCycle
import com.media.bus.reservation.contract.entity.enums.PaymentMethod
import com.media.bus.reservation.reservation.dto.request.CompleteToContractRequest
import com.media.bus.reservation.reservation.dto.request.CreateStopReservationRequest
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
import org.junit.jupiter.params.provider.ValueSource
import java.math.BigDecimal
import java.time.OffsetDateTime
import java.util.*

/** 회원 예약 신청과 관리자 상태 변경, 계약 전환이 받는 값의 규칙 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@Timeout(60)
@DisplayName("회원 예약의 입력과 상태 규칙")
class ReservationRequestRuleSpecTest {

    private val env = BookingTestEnv.h2()

    @AfterAll
    fun tearDown() = env.close()

    private fun completeRequest(payAmount: String) = CompleteToContractRequest(
        contractName = "테스트 계약",
        totalAmount = BigDecimal("1000"),
        payAmount = BigDecimal(payAmount),
        paymentCycle = PaymentCycle.MONTHLY,
        paymentMethod = PaymentMethod.BANK_TRANSFER,
        contractStartDate = today().kst(),
        contractEndDate = today().plusDays(365).kst(),
        note = null,
    )

    /** 상담 중인 회원 예약을 만든다 */
    private fun consulting(): UUID = env.reserved(UUID.randomUUID(), env.stop()).also {
        env.reservations.updateReservationStatus(it, ReservationStatus.CONSULTING, null)
    }

    /** 예약의 정류장에 저장된 계약 수 */
    private fun contractCountOf(reservationId: UUID): Long =
        env.contractCountOn(checkNotNull(env.stopInfo(env.saved(reservationId).stopId)))

    @Test
    fun `희망 시작일이 어제면 요청 전체가 00260이고 예약이 하나도 저장되지 않는다`() {
        val stops = List(2) { env.stop() }
        val principal = MemberPrincipal(UUID.randomUUID(), MemberType.MEMBER, true, emptySet(), LoginSite.USER)
        val request = CreateStopReservationRequest(stops.map { it.id }.toSet(), OffsetDateTime.now(KST), today().minusDays(1))

        assertRejected(CommonResult.VALIDATION_FAIL) { env.reservations.createReservation(principal, request) }

        assertThat(stops.flatMap { env.savedOn(it) }).isEmpty()
    }

    @Test
    fun `희망 시작일이 오늘이면 예약된다`() {
        val stop = env.stop()

        val item = env.reserve(UUID.randomUUID(), stop, today())

        assertThat(item.success).describedAs(item.errorCode).isTrue()
        val saved = env.savedOn(stop).single()
        assertThat(saved.id).isEqualTo(item.reservationId)
        assertThat(saved.status).isEqualTo(ReservationStatus.PENDING)
    }

    @Test
    fun `지금 계약 중인 정류장은 계약 시작 전 날짜로 신청해도 예약이 생기지 않는다`() {
        val stop = env.stop().also { env.insertContract(it, today().minusDays(10).kst(), today().plusDays(10).kst()) }

        assertRejected(CommonResult.VALIDATION_FAIL) { env.reserve(UUID.randomUUID(), stop, today().minusDays(20)) }

        assertThat(env.savedOn(stop)).isEmpty()
    }

    @Test
    fun `상담 중인 예약을 상태 변경으로 완료하면 R0006이고 만료 일시와 상담 이력이 그대로다`() {
        val id = consulting()
        val historyBefore = env.consultationsOf(id)

        env.assertRejectedWithoutChange(id, ReservationResult.RESERVATION_INVALID_STATE_TRANSITION) {
            env.reservations.updateReservationStatus(id, ReservationStatus.COMPLETED, null)
        }

        assertThat(env.saved(id).status).isEqualTo(ReservationStatus.CONSULTING)
        assertThat(env.saved(id).holdExpiresAt).isNotNull()
        assertThat(env.consultationsOf(id)).containsExactlyInAnyOrderElementsOf(historyBefore)
        assertThat(contractCountOf(id)).isZero()
    }

    @ParameterizedTest
    @ValueSource(strings = ["1000", "9999999999999.99"])
    fun `계약 전환은 예약을 완료하고 계약 하나를 만들며 납부 금액은 정수 13자리와 소수 2자리까지 받는다`(payAmount: String) {
        val id = consulting()

        env.reservations.completeReservationToContract(id, completeRequest(payAmount))

        assertThat(env.saved(id).status).isEqualTo(ReservationStatus.COMPLETED)
        assertThat(contractCountOf(id)).isEqualTo(1)
    }

    @ParameterizedTest
    @ValueSource(strings = ["10000000000000", "1000.001"])
    fun `계약 전환의 납부 금액이 자릿수를 넘으면 00260이고 예약은 상담 중 그대로다`(payAmount: String) {
        val id = consulting()

        env.assertRejectedWithoutChange(id, CommonResult.VALIDATION_FAIL) {
            env.reservations.completeReservationToContract(id, completeRequest(payAmount))
        }

        assertThat(env.saved(id).status).isEqualTo(ReservationStatus.CONSULTING)
        assertThat(contractCountOf(id)).isZero()
    }

    @Test
    fun `만료 시각이 지난 선점은 정리되기 전에도 회원 한도에 세지 않고 만료 전이면 R0009다`() {
        BookingTestEnv.h2(HoldProperties(maxActivePerMember = 1)).use { limited ->
            val memberId = UUID.randomUUID()
            val held = limited.reserved(memberId, limited.stop())
            val next = limited.stop()

            val blocked = limited.reserve(memberId, next)
            limited.passHold(held)
            val allowed = limited.reserve(memberId, next)

            assertThat(blocked.success to blocked.errorCode).isEqualTo(false to ReservationResult.RESERVATION_LIMIT_EXCEEDED.code)
            assertThat(allowed.success).describedAs(allowed.errorCode).isTrue()
            assertThat(limited.savedOn(next).map { it.id }).hasSize(1)
        }
    }
}
