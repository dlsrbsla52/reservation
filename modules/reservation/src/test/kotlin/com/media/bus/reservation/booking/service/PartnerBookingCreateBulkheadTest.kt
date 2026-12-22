package com.media.bus.reservation.booking.service

import com.media.bus.common.result.type.CommonResult
import com.media.bus.reservation.booking.dto.CreatePartnerBookingCommand
import com.media.bus.reservation.booking.lock.BookingLockPreparer
import com.media.bus.reservation.contracttarget.service.ContractTargetService
import com.media.bus.reservation.reservation.hold.HoldProperties
import com.media.bus.reservation.reservation.hold.StopHoldGate
import com.media.bus.reservation.reservation.service.StopResolutionService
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

/** 신청 묶음이 기본 유지 기간을 읽을 때 DB 자리가 없으면 요청 전체를 429로 끝내지 않고 정류장마다 00270으로 돌려준다 */
@DisplayName("파트너 신청 묶음의 DB 자리 부족")
class PartnerBookingCreateBulkheadTest {

    private val stopResolutionService = mockk<StopResolutionService>()
    private val partnerBookingService = mockk<PartnerBookingService>()
    private val settingService = mockk<PartnerBookingSettingService>()
    private val bookingLockPreparer = mockk<BookingLockPreparer>()
    private val stopHoldGate = mockk<StopHoldGate>()

    private val facade = PartnerBookingFacade(
        stopResolutionService,
        partnerBookingService,
        mockk<BookingConfirmService>(),
        settingService,
        mockk<ContractTargetService>(),
        bookingLockPreparer,
        stopHoldGate,
        HoldProperties(),
    )

    private fun command(stopIds: List<UUID>) = CreatePartnerBookingCommand(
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
    )

    @Test
    fun `기본 유지 기간을 읽을 때 DB 자리가 없으면 정류장마다 00270을 요청 순서로 주고 정류장을 잡으러 가지 않는다`() {
        every { settingService.findDefaultHoldDays() } throws BulkheadFullException.createBulkheadFullException(Bulkhead.ofDefaults("dummy"))
        val stopIds = List(3) { UUID.randomUUID() }

        val batch = facade.create(command(stopIds))

        assertThat(batch.items.map { it.stopId }).containsExactlyElementsOf(stopIds)
        assertThat(batch.items.map { it.errorCode }).containsOnly(CommonResult.BULKHEAD_FULL.code)
        assertThat(batch.items.map { it.success }).containsOnly(false)
        assertThat(batch.items.map { it.bookingId }).containsOnly(null)
        assertThat(batch.items.map { it.message }).containsOnly(CommonResult.BULKHEAD_FULL.message)
        verify(exactly = 0) { stopHoldGate.tryEnter(any(), any()) }
        verify(exactly = 0) { partnerBookingService.create(any(), any(), any(), any(), any()) }
    }
}
