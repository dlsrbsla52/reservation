package com.media.bus.reservation.booking.service

import com.media.bus.common.result.type.CommonResult
import com.media.bus.reservation.booking.dto.CreatePartnerBookingCommand
import com.media.bus.reservation.booking.dto.PartnerBookingBatch
import com.media.bus.reservation.reservation.dto.response.StopInfo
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
import java.util.*

/** 정류장별 계약 개월 수의 저장, 공통 값으로 채우기, 계약 겹침 판정, 입력 거절을 본다 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@Timeout(60)
@DisplayName("파트너 부킹 신청의 정류장별 계약 개월 수")
class PartnerBookingStopMonthsSpecTest {

    private val env = BookingTestEnv.h2()

    private val agency = UUID.randomUUID()
    private val startDate = today().plusDays(30)

    @AfterAll
    fun tearDown() = env.close()

    private fun command(
        stops: List<StopInfo>,
        contractMonths: Int,
        stopContractMonths: Map<UUID, Int>,
    ) = CreatePartnerBookingCommand(
        agencyId = agency,
        requesterId = UUID.randomUUID(),
        stopIds = stops.map { it.id },
        desiredStartDate = startDate,
        contractMonths = contractMonths,
        stopContractMonths = stopContractMonths,
        advertiserName = BookingTestEnv.TEST_ADVERTISER,
        contactName = BookingTestEnv.TEST_CONTACT_NAME,
        contactPhone = BookingTestEnv.TEST_CONTACT_PHONE,
        contactEmail = BookingTestEnv.TEST_CONTACT_EMAIL,
        memo = null,
    )

    private fun create(
        stops: List<StopInfo>,
        contractMonths: Int,
        stopContractMonths: Map<UUID, Int>,
    ): PartnerBookingBatch = env.bookings.create(command(stops, contractMonths, stopContractMonths))

    private fun savedMonthsOf(stop: StopInfo): Int? = env.savedOn(stop).single().contractMonths

    /** 희망 시작일에서 [months]개월 뒤 0시(한국)에 시작하는 계약을 넣는다 */
    private fun insertContractAfter(stop: StopInfo, months: Long) {
        val start = startDate.plusMonths(months).kst()
        env.insertContract(stop, start, start.plusDays(30))
    }

    @Test
    fun `정류장별 개월 수를 주면 부킹마다 그 정류장의 개월 수가 저장된다`() {
        val stops = List(3) { env.stop() }

        val batch = create(stops, contractMonths = 3, stopContractMonths = stops.map { it.id }.zip(listOf(6, 12, 24)).toMap())

        batch.items.forEach { it.assertBooked() }
        assertThat(stops.map(::savedMonthsOf)).containsExactly(6, 12, 24)
    }

    @Test
    fun `정류장별 개월 수를 주지 않은 정류장은 공통 개월 수로 저장된다`() {
        val own = env.stop()
        val common = env.stop()

        val batch = create(listOf(own, common), contractMonths = 3, stopContractMonths = mapOf(own.id to 6))

        batch.items.forEach { it.assertBooked() }
        assertThat(savedMonthsOf(own)).isEqualTo(6)
        assertThat(savedMonthsOf(common)).isEqualTo(3)
    }

    @Test
    fun `정류장별 개월 수 없이 신청하면 모두 공통 개월 수로 저장된다`() {
        val stops = List(2) { env.stop() }

        val batch = env.apply(agency, *stops.toTypedArray(), startDate = startDate, contractMonths = 5)

        batch.items.forEach { it.assertBooked() }
        assertThat(stops.map(::savedMonthsOf)).containsOnly(5)
    }

    @Test
    fun `공통 개월 수로는 계약과 겹쳐도 자기 개월 수로 겹치지 않는 정류장은 성공한다`() {
        val own = env.stop()
        val common = env.stop()
        listOf(own, common).forEach { insertContractAfter(it, months = 2) }

        val batch = create(listOf(own, common), contractMonths = 12, stopContractMonths = mapOf(own.id to 2))

        batch.items[0].assertBooked()
        batch.items[1].assertFailed(ReservationResult.STOP_ALREADY_BOOKED)
        assertThat(savedMonthsOf(own)).isEqualTo(2)
        assertThat(env.savedOn(common)).isEmpty()
    }

    @Test
    fun `공통 개월 수로는 겹치지 않아도 자기 개월 수로 계약과 겹치는 정류장만 R0016이다`() {
        val own = env.stop()
        val common = env.stop()
        listOf(own, common).forEach { insertContractAfter(it, months = 2) }

        val batch = create(listOf(own, common), contractMonths = 2, stopContractMonths = mapOf(own.id to 3))

        batch.items[0].assertFailed(ReservationResult.STOP_ALREADY_BOOKED)
        batch.items[1].assertBooked()
        assertThat(env.savedOn(own)).isEmpty()
        assertThat(savedMonthsOf(common)).isEqualTo(2)
    }

    @Test
    fun `신청하지 않은 정류장의 개월 수가 있으면 전체가 00260이고 아무것도 저장되지 않는다`() {
        val stops = List(2) { env.stop() }
        val stranger = env.stop()

        assertRejected(CommonResult.VALIDATION_FAIL) {
            create(stops, contractMonths = 3, stopContractMonths = mapOf(stops[0].id to 6, stranger.id to 6))
        }

        assertThat((stops + stranger).flatMap { env.savedOn(it) }).isEmpty()
    }

    @ParameterizedTest
    @ValueSource(ints = [0, 61])
    fun `정류장별 개월 수가 하나라도 0이나 61이면 전체가 00260이고 아무것도 저장되지 않는다`(months: Int) {
        val stops = List(3) { env.stop() }

        assertRejected(CommonResult.VALIDATION_FAIL) {
            create(stops, contractMonths = 3, stopContractMonths = mapOf(stops[0].id to 6, stops[1].id to months))
        }

        assertThat(stops.flatMap { env.savedOn(it) }).isEmpty()
    }

    @ParameterizedTest
    @ValueSource(ints = [1, 60])
    fun `정류장별 개월 수는 1과 60도 저장된다`(months: Int) {
        val stop = env.stop()

        val batch = create(listOf(stop), contractMonths = 3, stopContractMonths = mapOf(stop.id to months))

        batch.items.single().assertBooked()
        assertThat(savedMonthsOf(stop)).isEqualTo(months)
    }
}
