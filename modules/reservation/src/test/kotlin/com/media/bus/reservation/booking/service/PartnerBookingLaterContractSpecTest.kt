package com.media.bus.reservation.booking.service

import com.media.bus.reservation.booking.dto.SlotState
import com.media.bus.reservation.contract.dto.request.CreateContractRequest
import com.media.bus.reservation.contract.entity.enums.ContractStatus
import com.media.bus.reservation.contract.entity.enums.PaymentCycle
import com.media.bus.reservation.contract.entity.enums.PaymentMethod
import com.media.bus.reservation.reservation.dto.response.StopInfo
import com.media.bus.reservation.reservation.entity.enums.BookingChannel
import com.media.bus.reservation.reservation.entity.enums.ReservationStatus
import com.media.bus.reservation.reservation.result.ReservationResult
import com.media.bus.reservation.support.*
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.*
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.EnumSource
import java.math.BigDecimal
import java.time.Duration
import java.time.OffsetDateTime
import java.util.*

/** 희망 시작일보다 늦게 시작하는 계약이 신청 기간과 겹칠 때 신청을 막고, 개월 수 없는 정류장 상태는 지금처럼 막고, 확정은 넣은 기간과 겹칠 때만 막고, 회원 예약은 희망 시작일 하루와 겹칠 때만 막는지 본다 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@Timeout(60)
@DisplayName("희망 시작일 뒤에 시작하는 계약과 파트너 부킹")
class PartnerBookingLaterContractSpecTest {

    private val env = BookingTestEnv.h2()

    private val admin = UUID.randomUUID()
    private val agency = UUID.randomUUID()
    private val startDate = today().plusDays(30)

    @AfterAll
    fun tearDown() = env.close()

    /** 희망 시작일 0시(한국)에서 [after]만큼 뒤에 시작해 30일 이어지는 계약을 넣는다 */
    private fun insertLaterContract(
        stop: StopInfo,
        after: Duration,
        status: ContractStatus = ContractStatus.ACTIVE,
    ) {
        val start = startDate.kst().plus(after)
        env.insertContract(stop, start, start.plusDays(30), status)
    }

    /** 희망 시작일 10일 전에 시작해 희망 시작일 0시(한국)에서 [endSeconds]초 뒤에 끝나는 계약을 넣는다 */
    private fun insertContractEndingAround(stop: StopInfo, endSeconds: Long) {
        env.insertContract(stop, startDate.minusDays(10).kst(), startDate.kst().plusSeconds(endSeconds))
    }

    private fun stateOf(stop: StopInfo): SlotState? = env.bookings.findSlotStates(listOf(stop.id), startDate, UUID.randomUUID())[stop.id]

    private fun contractRequest(
        stop: StopInfo,
        start: OffsetDateTime,
        end: OffsetDateTime,
    ) = CreateContractRequest(
        stopId = stop.id,
        contractName = "테스트 계약",
        totalAmount = BigDecimal("1000"),
        payAmount = null,
        paymentCycle = PaymentCycle.MONTHLY,
        paymentMethod = PaymentMethod.BANK_TRANSFER,
        memberId = null,
        note = null,
        contractStartDate = start,
        contractEndDate = end,
    )

    @ParameterizedTest
    @CsvSource(
        "PT1S, ACTIVE, 1",
        "P1D, ACTIVE, 1",
        "P180D, ACTIVE, 12",
        "PT1S, PENDING, 1",
        "P1D, PENDING, 1",
    )
    fun `신청 기간 안에 시작하는 점유 계약이 있으면 신청은 R0016이고 저장되지 않는다`(
        after: Duration,
        status: ContractStatus,
        months: Int,
    ) {
        val stop = env.stop()
        insertLaterContract(stop, after, status)

        val item = env.applyOne(agency, stop, startDate, contractMonths = months)

        item.assertFailed(ReservationResult.STOP_ALREADY_BOOKED)
        assertThat(env.savedOn(stop)).isEmpty()
    }

    @ParameterizedTest
    @CsvSource(
        "1, -1, false",
        "1, 0, true",
        "1, 86400, true",
        "3, -1, false",
        "3, 0, true",
        "60, -1, false",
        "60, 0, true",
    )
    fun `신청 기간 끝 0시나 그 뒤에 시작하는 계약은 신청을 막지 않고 1초라도 앞이면 R0016이다`(
        months: Long,
        offsetSeconds: Long,
        bookable: Boolean,
    ) {
        val stop = env.stop()
        val periodEnd = startDate.plusMonths(months).kst()
        env.insertContract(stop, periodEnd.plusSeconds(offsetSeconds), periodEnd.plusDays(30))

        val item = env.applyOne(agency, stop, startDate, contractMonths = months.toInt())

        if (bookable) item.assertBooked() else item.assertFailed(ReservationResult.STOP_ALREADY_BOOKED)

        assertThat(env.savedOn(stop)).hasSize(if (bookable) 1 else 0)
    }

    @ParameterizedTest
    @CsvSource("1, -1, false", "1, 0, true", "12, -1, false", "12, 0, true")
    fun `개월 수를 주면 정류장 상태도 신청 기간으로 보고 기간 끝 0시부터 시작하는 계약은 비었음이다`(
        months: Long,
        offsetSeconds: Long,
        available: Boolean,
    ) {
        val stop = env.stop()
        val periodEnd = startDate.plusMonths(months).kst()
        env.insertContract(stop, periodEnd.plusSeconds(offsetSeconds), periodEnd.plusDays(30))

        val state = env.bookings.findSlotStates(listOf(stop.id), startDate, UUID.randomUUID(), months.toInt())[stop.id]

        assertThat(state).isEqualTo(if (available) SlotState.Available else SlotState.Booked)
        assertThat(stateOf(stop)).isEqualTo(SlotState.Booked)
    }

    @ParameterizedTest
    @CsvSource(
        "PT1S, ACTIVE",
        "P1D, ACTIVE",
        "P180D, ACTIVE",
        "PT1S, PENDING",
        "P1D, PENDING",
    )
    fun `희망 시작일보다 늦게 시작하는 계약이 있으면 정류장 상태는 남이 잡음이다`(after: Duration, status: ContractStatus) {
        val stop = env.stop()
        insertLaterContract(stop, after, status)

        assertThat(stateOf(stop)).isEqualTo(SlotState.Booked)
    }

    @ParameterizedTest
    @CsvSource(
        "PT1S, ACTIVE",
        "P1D, ACTIVE",
        "P180D, ACTIVE",
        "PT1S, PENDING",
        "P1D, PENDING",
    )
    fun `가부킹 뒤에 희망 시작일보다 늦게 시작하는 계약이 생겨도 승인되고 그 계약과 겹치는 기간의 확정은 R0008이며 겹치지 않는 기간은 확정된다`(after: Duration, status: ContractStatus) {
        val stop = env.stop()
        val bookingId = env.book(agency, stop, startDate = startDate)
        insertLaterContract(stop, after, status)
        val contractDay = startDate.kst().plus(after).toLocalDate()

        env.approveAll(bookingId, adminId = admin)
        val overlapped = env.unchangedAfter(bookingId) {
            env.bookings.confirm(admin, env.confirmOf(bookingId, start = today(), end = contractDay))
        }
        env.confirmAll(bookingId, start = today(), end = contractDay.minusDays(1))

        assertThat(overlapped.failedCodes()).containsExactly(bookingId to ReservationResult.STOP_UNDER_CONTRACT.code)
        assertThat(env.saved(bookingId).status).isEqualTo(ReservationStatus.CONFIRMED)
    }

    @Test
    fun `가부킹 뒤에 관리자가 직접 등록한 계약도 넣은 기간과 겹치면 확정은 R0008이다`() {
        val stop = env.stop()
        val bookingId = env.bookApproved(agency, stop, startDate = startDate)
        env.contracts.createContract(contractRequest(stop, startDate.plusDays(1).kst(), startDate.plusDays(60).kst()))
        assertThat(env.contractCountOn(stop)).isEqualTo(1)

        val overlapped = env.unchangedAfter(bookingId) {
            env.bookings.confirm(admin, env.confirmOf(bookingId, start = startDate, end = startDate.plusDays(1)))
        }
        env.confirmAll(bookingId, start = startDate, end = startDate)

        assertThat(overlapped.failedCodes()).containsExactly(bookingId to ReservationResult.STOP_UNDER_CONTRACT.code)
        assertThat(env.saved(bookingId).status).isEqualTo(ReservationStatus.CONFIRMED)
    }

    @Test
    fun `희망 시작일이 지난 부킹도 넣은 기간과 겹치는 계약만 확정을 막는다`() {
        val stop = env.stop()
        val bookingId = env.bookApproved(agency, stop).also { env.setDesiredStartDate(it, today().minusDays(3)) }
        env.insertContract(stop, today().plusDays(1).kst(), today().plusDays(30).kst())

        val overlapped = env.unchangedAfter(bookingId) {
            env.bookings.confirm(admin, env.confirmOf(bookingId, start = today(), end = today().plusDays(1)))
        }
        env.confirmAll(bookingId, start = today(), end = today())

        assertThat(overlapped.failedCodes()).containsExactly(bookingId to ReservationResult.STOP_UNDER_CONTRACT.code)
        assertThat(env.saved(bookingId).status).isEqualTo(ReservationStatus.CONFIRMED)
    }

    @ParameterizedTest
    @CsvSource("-1, true", "0, true", "1, false")
    fun `희망 시작일 0시까지 끝나는 계약은 신청을 막지 않고 1초라도 뒤에 끝나면 R0016이다`(endSeconds: Long, bookable: Boolean) {
        val stop = env.stop()
        insertContractEndingAround(stop, endSeconds)

        val item = env.applyOne(agency, stop, startDate)

        if (bookable) item.assertBooked() else item.assertFailed(ReservationResult.STOP_ALREADY_BOOKED)

        assertThat(env.savedOn(stop)).hasSize(if (bookable) 1 else 0)
    }

    @ParameterizedTest
    @CsvSource("-1, true", "0, true", "1, false")
    fun `희망 시작일 0시까지 끝나는 계약은 비었음이고 1초라도 뒤에 끝나면 남이 잡음이다`(endSeconds: Long, available: Boolean) {
        val stop = env.stop()
        insertContractEndingAround(stop, endSeconds)

        assertThat(stateOf(stop)).isEqualTo(if (available) SlotState.Available else SlotState.Booked)
    }

    @ParameterizedTest
    @CsvSource("-1, true", "0, true", "1, false")
    fun `확정 시작일 0시까지 끝나는 계약은 확정을 막지 않고 1초라도 뒤에 끝나면 R0008이다`(endSeconds: Long, confirmable: Boolean) {
        val stop = env.stop()
        val bookingId = env.bookApproved(agency, stop, startDate = startDate)
        insertContractEndingAround(stop, endSeconds)

        if (confirmable) {
            env.confirmAll(bookingId, start = startDate)
            assertThat(env.saved(bookingId).status).isEqualTo(ReservationStatus.CONFIRMED)
        } else {
            val result = env.unchangedAfter(bookingId) { env.bookings.confirm(admin, env.confirmOf(bookingId, start = startDate)) }
            assertThat(result.failedCodes()).containsExactly(bookingId to ReservationResult.STOP_UNDER_CONTRACT.code)
        }
    }

    @ParameterizedTest
    @EnumSource(ContractStatus::class, names = ["CANCELLED", "EXPIRED"])
    fun `취소되거나 만료된 계약은 희망 시작일보다 늦게 시작해도 정류장 상태와 신청과 확정을 막지 않는다`(status: ContractStatus) {
        val stop = env.stop()
        insertLaterContract(stop, Duration.ofDays(1), status)

        assertThat(stateOf(stop)).isEqualTo(SlotState.Available)
        val item = env.applyOne(agency, stop, startDate)
        item.assertBooked()
        val bookingId = checkNotNull(item.bookingId)
        insertLaterContract(stop, Duration.ofDays(60), status)
        env.approveAll(bookingId, adminId = admin)
        env.confirmAll(bookingId, start = startDate, end = startDate.plusDays(120))

        assertThat(env.saved(bookingId).status).isEqualTo(ReservationStatus.CONFIRMED)
    }

    @ParameterizedTest
    @EnumSource(ContractStatus::class, names = ["ACTIVE", "PENDING"])
    fun `희망 시작일 안에서 1초라도 늦게 시작하는 계약이 있으면 회원 예약은 R0008이고 저장되지 않는다`(status: ContractStatus) {
        val stop = env.stop()
        insertLaterContract(stop, Duration.ofSeconds(1), status)

        val item = env.reserve(UUID.randomUUID(), stop, startDate)

        assertThat(item.errorCode).isEqualTo(ReservationResult.STOP_UNDER_CONTRACT.code)
        assertThat(env.savedOn(stop)).isEmpty()
    }

    @ParameterizedTest
    @CsvSource(
        "P1D, ACTIVE",
        "P180D, ACTIVE",
        "P1D, PENDING",
    )
    fun `희망 시작일 다음 날부터 시작하는 계약이 있어도 회원 예약은 저장된다`(after: Duration, status: ContractStatus) {
        val stop = env.stop()
        insertLaterContract(stop, after, status)

        val item = env.reserve(UUID.randomUUID(), stop, startDate)

        assertThat(item.errorCode).isNull()
        val saved = env.savedOn(stop).single()
        assertThat(saved.id).isEqualTo(item.reservationId)
        assertThat(saved.channel).isEqualTo(BookingChannel.MEMBER)
        assertThat(saved.status).isEqualTo(ReservationStatus.PENDING)
        assertThat(saved.desiredStartDate).isEqualTo(startDate)
    }
}
