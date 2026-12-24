package com.media.bus.reservation.booking.service

import com.media.bus.common.exceptions.BusinessException
import com.media.bus.common.exceptions.ServiceException
import com.media.bus.common.result.Result
import com.media.bus.common.result.type.CommonResult
import com.media.bus.reservation.booking.dto.CreatePartnerBookingCommand
import com.media.bus.reservation.booking.dto.PartnerBookingBatch
import com.media.bus.reservation.reservation.dto.response.StopInfo
import com.media.bus.reservation.reservation.entity.ReservationEntity
import com.media.bus.reservation.reservation.hold.StopHoldGate
import com.media.bus.reservation.reservation.port.StopLookupPort
import com.media.bus.reservation.reservation.result.ReservationResult
import com.media.bus.reservation.reservation.service.StopResolutionService
import com.media.bus.reservation.slot.BookingLockPreparer
import com.media.bus.reservation.slot.StopSlot
import com.media.bus.reservation.support.assertBooked
import com.media.bus.reservation.support.assertFailed
import com.media.bus.reservation.support.today
import io.github.resilience4j.bulkhead.Bulkhead
import io.github.resilience4j.bulkhead.BulkheadFullException
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import java.util.*

/** 신청 묶음에서 정류장 하나나 정류장 조회가 실패해도 나머지 결과를 잃지 않는다 */
@DisplayName("파트너 신청 묶음의 부분 실패")
class PartnerBookingPartialFailureSpecTest {

    private val stopLookupPort = mockk<StopLookupPort>()
    private val partnerBookingService = mockk<PartnerBookingService>()
    private val settingService = mockk<PartnerBookingSettingService>()
    private val bookingLockPreparer = mockk<BookingLockPreparer>(relaxUnitFun = true)
    private val stopHoldGate = mockk<StopHoldGate>(relaxUnitFun = true)

    private val creator = PartnerBookingCreator(
        StopResolutionService(stopLookupPort),
        partnerBookingService,
        settingService,
        bookingLockPreparer,
        stopHoldGate,
    )

    private val stops = List(3) { stopInfo(it) }
    private val stopIds = stops.map { it.id }
    private val bookingIds = stopIds.associateWith { UUID.randomUUID() }
    private val saved = bookingIds.mapValues { (_, bookingId) -> savedBooking(bookingId) }
    private val blockedId = stopIds[1]

    init {
        every { settingService.findDefaultHoldDays() } returns null
        every { stopLookupPort.findStopsForSale(any()) } returns stops
        every { stopHoldGate.tryEnter(any(), any()) } answers {
            StopHoldGate.Pass(StopHoldGate.keyOf(firstArg(), StopSlot.DEFAULT_NO), "token")
        }
        every { stopHoldGate.holding<Any>(any(), any()) } answers { callOriginal() }
        every { partnerBookingService.create(any(), any(), any(), any(), any()) } answers { saved.getValue(thirdArg<StopInfo>().id) }
    }

    private fun stopInfo(number: Int) = StopInfo(
        id = UUID.randomUUID(),
        stopId = "90000000$number",
        stopName = "테스트 정류장 $number",
        arsNo = "9000$number",
        bookable = true,
    )

    private fun savedBooking(bookingId: UUID): ReservationEntity = mockk<ReservationEntity>().also {
        every { it.id.value } returns bookingId
        every { it.holdExpiresAt } returns null
    }

    private fun bulkheadFull() = BulkheadFullException.createBulkheadFullException(Bulkhead.ofDefaults("dummy"))

    private fun create(): PartnerBookingBatch = creator.create(
        CreatePartnerBookingCommand(
            agencyId = UUID.randomUUID(),
            requesterId = UUID.randomUUID(),
            stopIds = stopIds,
            desiredStartDate = today().plusDays(30),
            contractMonths = 1,
            advertiserName = "테스트병원",
            contactName = "테스트담당",
            contactPhone = "010-0000-0000",
            contactEmail = "contact@example.com",
            memo = null,
        ),
    )

    /** 가운데 정류장의 게이트를 못 얻고 점유자를 확인하다 [failure]가 나게 한다 */
    private fun blockGateAndFail(failure: Exception) {
        every { stopHoldGate.tryEnter(blockedId, any()) } returns null
        every { partnerBookingService.findHeldResult(blockedId, any(), any()) } throws failure
    }

    /** 결과가 요청 순서이고 가운데 정류장만 [expected]로 실패했는지 확인한다 */
    private fun assertOnlyMiddleFailed(batch: PartnerBookingBatch, expected: Result) {
        assertThat(batch.items.map { it.stopId }).containsExactlyElementsOf(stopIds)
        batch.items[0].assertBooked()
        batch.items[1].assertFailed(expected)
        batch.items[2].assertBooked()
        assertThat(batch.items.map { it.bookingId }).containsExactly(bookingIds[stopIds[0]], null, bookingIds[stopIds[2]])
    }

    /** 정류장 조회가 [failure]로 끝나면 모두 [expected]로 실패하고 저장하러 가지 않는지 확인한다 */
    private fun assertAllFailedWithoutSaving(failure: Exception, expected: Result) {
        every { stopLookupPort.findStopsForSale(any()) } throws failure

        val batch = create()

        assertThat(batch.items.map { it.stopId }).containsExactlyElementsOf(stopIds)
        batch.items.forEach { it.assertFailed(expected) }
        verify(exactly = 0) { partnerBookingService.create(any(), any(), any(), any(), any()) }
    }

    @Test
    fun `점유자를 확인할 때 DB 자리가 없으면 그 정류장만 00270이고 앞뒤 정류장의 부킹은 결과에 남는다`() {
        blockGateAndFail(bulkheadFull())

        assertOnlyMiddleFailed(create(), CommonResult.BULKHEAD_FULL)
    }

    @Test
    fun `점유자를 확인할 때 예상 밖의 예외가 나면 그 정류장만 00100이고 앞뒤 정류장의 부킹은 결과에 남는다`() {
        blockGateAndFail(IllegalStateException("연결 끊김"))

        assertOnlyMiddleFailed(create(), CommonResult.ERROR)
    }

    @Test
    fun `게이트를 얻지 못한 정류장은 점유로 확정하지도 놓지도 않는다`() {
        val blockedKey = StopHoldGate.keyOf(blockedId, StopSlot.DEFAULT_NO)
        blockGateAndFail(bulkheadFull())
        create()
        blockGateAndFail(IllegalStateException("연결 끊김"))
        create()
        every { partnerBookingService.findHeldResult(blockedId, any(), any()) } returns ReservationResult.STOP_ALREADY_BOOKED

        assertOnlyMiddleFailed(create(), ReservationResult.STOP_ALREADY_BOOKED)

        verify(exactly = 0) { stopHoldGate.confirm(match { it.key == blockedKey }) }
        verify(exactly = 0) { stopHoldGate.leave(match { it.key == blockedKey }) }
    }

    @Test
    fun `정류장을 조회할 때 DB 자리가 없으면 모든 정류장이 00270이고 저장하러 가지 않는다`() {
        assertAllFailedWithoutSaving(bulkheadFull(), CommonResult.BULKHEAD_FULL)
    }

    @Test
    fun `정류장 조회가 00270 비즈니스 예외로 끝나도 모든 정류장이 00270이고 저장하러 가지 않는다`() {
        assertAllFailedWithoutSaving(BusinessException(CommonResult.BULKHEAD_FULL), CommonResult.BULKHEAD_FULL)
    }

    @Test
    fun `정류장 조회가 그 밖의 예외로 끝나면 모든 정류장이 00100이고 저장하러 가지 않는다`() {
        assertAllFailedWithoutSaving(IllegalStateException("연결 끊김"), CommonResult.ERROR)
        assertAllFailedWithoutSaving(ServiceException(CommonResult.SERVICE_ERROR), CommonResult.ERROR)
    }

    @Test
    fun `조회 결과에 없는 정류장만 R0012이고 나머지는 성공한다`() {
        every { stopLookupPort.findStopsForSale(any()) } returns stops.filter { it.id != blockedId }

        assertOnlyMiddleFailed(create(), ReservationResult.STOP_NOT_FOUND)
    }
}
