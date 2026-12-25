package com.media.bus.reservation.booking.service

import com.media.bus.common.exceptions.BusinessException
import com.media.bus.common.result.Result
import com.media.bus.common.result.type.CommonResult
import com.media.bus.common.test.LogCapture
import com.media.bus.reservation.booking.dto.CreatePartnerBookingCommand
import com.media.bus.reservation.booking.dto.PartnerBookingItem
import com.media.bus.reservation.reservation.hold.StopHoldGate
import com.media.bus.reservation.reservation.port.StopLookupPort
import com.media.bus.reservation.reservation.service.StopResolutionService
import com.media.bus.reservation.slot.BookingLockPreparer
import com.media.bus.reservation.support.assertFailed
import com.media.bus.reservation.support.today
import io.github.resilience4j.bulkhead.Bulkhead
import io.github.resilience4j.bulkhead.BulkheadFullException
import io.mockk.every
import io.mockk.mockk
import org.apache.logging.log4j.Level
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import java.util.*

/** 신청 묶음의 정류장 조회가 실패하면 어느 회사의 어느 정류장인지 로그로 찾을 수 있다 */
@DisplayName("파트너 신청 묶음의 정류장 조회 실패 로그")
class PartnerBookingLookupFailureLogSpecTest {

    private val stopLookupPort = mockk<StopLookupPort>()
    private val settingService = mockk<PartnerBookingSettingService>().also { every { it.findDefaultHoldDays() } returns null }
    private val creator = PartnerBookingCreator(
        StopResolutionService(stopLookupPort),
        mockk<PartnerBookingService>(),
        settingService,
        mockk<BookingLockPreparer>(),
        mockk<StopHoldGate>(),
    )

    private val command = CreatePartnerBookingCommand(
        agencyId = UUID.randomUUID(),
        requesterId = UUID.randomUUID(),
        stopIds = List(3) { UUID.randomUUID() },
        desiredStartDate = today().plusDays(30),
        contractMonths = 1,
        advertiserName = "테스트병원",
        contactName = "테스트담당",
        contactPhone = "010-0000-0000",
        contactEmail = "contact@example.com",
        memo = null,
    )

    /** 모든 정류장이 [expected]이고, 회사와 정류장 ID가 모두 든 스택 없는 WARN이 하나 있는지 확인한다 */
    private fun assertLoggedWithIds(failure: Exception, expected: Result) {
        every { stopLookupPort.findStopsForSale(any()) } throws failure
        val items = mutableListOf<PartnerBookingItem>()

        val logs = LogCapture.of(PartnerBookingCreator::class, Level.INFO) { items += creator.create(command).items }

        assertThat(items.map { it.stopId }).containsExactlyElementsOf(command.stopIds)
        items.forEach { it.assertFailed(expected) }
        val ids = (command.stopIds + command.agencyId).map { it.toString() }
        val matched = logs.filter { log -> log.level == Level.WARN && ids.all { it in log.message } }
        assertThat(matched).describedAs(logs.toString()).hasSize(1)
        assertThat(matched.map { it.thrown }).containsOnlyNulls()
    }

    @Test
    fun `DB 자리가 없어 조회에 실패하면 결과는 00270이고 회사와 정류장 ID가 든 WARN을 남긴다`() {
        assertLoggedWithIds(BulkheadFullException.createBulkheadFullException(Bulkhead.ofDefaults("dummy")), CommonResult.BULKHEAD_FULL)
    }

    @Test
    fun `조회가 업무 예외로 거절되면 결과는 그 코드이고 회사와 정류장 ID가 든 WARN을 남긴다`() {
        assertLoggedWithIds(BusinessException(CommonResult.VALIDATION_FAIL), CommonResult.VALIDATION_FAIL)
    }

    @Test
    fun `조회가 예상 밖의 예외로 실패하면 결과는 00100이고 회사와 정류장 ID가 든 WARN을 남긴다`() {
        assertLoggedWithIds(IllegalStateException("연결 끊김"), CommonResult.ERROR)
    }
}
