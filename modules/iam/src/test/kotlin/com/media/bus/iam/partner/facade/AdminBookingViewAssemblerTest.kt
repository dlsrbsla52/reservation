package com.media.bus.iam.partner.facade

import com.media.bus.common.web.wrapper.PageResult
import com.media.bus.iam.partner.service.BookingAgency
import com.media.bus.iam.partner.service.BookingAgencyService
import com.media.bus.iam.partner.service.PartnerContextService
import com.media.bus.iam.port.BookingStopLookupPort
import com.media.bus.iam.port.dto.booking.PartnerBookingInfo
import com.media.bus.iam.port.dto.stop.BookingStopInfo
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import java.time.LocalDate
import java.time.OffsetDateTime
import java.util.*

/** 부킹에 붙이는 정류장 값과 정류장 조회 횟수를 확인한다 */
@DisplayName("부킹 관리 응답의 정류장 값")
class AdminBookingViewAssemblerTest {

    private val bookingStopLookupPort = mockk<BookingStopLookupPort>()
    private val partnerContextService = mockk<PartnerContextService>()
    private val bookingAgencyService = mockk<BookingAgencyService>()
    private val assembler = AdminBookingViewAssembler(bookingStopLookupPort, partnerContextService, bookingAgencyService)
    private val agencyId = UUID.randomUUID()
    private val requesterId = UUID.randomUUID()

    @Test
    fun `정류장 값은 한 쪽에 한 번만 읽고 없는 정류장은 표준 ID가 빈 글자이며 나머지가 비어 있다`() {
        val known = booking()
        val missing = booking()
        val stopIds = setOf(known.stopId, missing.stopId)
        every { bookingAgencyService.findByIds(setOf(agencyId)) } returns mapOf(agencyId to BookingAgency("테스트 회사", true))
        every { partnerContextService.findNames(setOf(requesterId)) } returns mapOf(requesterId to "테스트 직원")
        every { bookingStopLookupPort.findBookingStops(stopIds) } returns mapOf(
            known.stopId to BookingStopInfo(
                standardStopId = "900000001",
                xCrd = "127.0276000",
                yCrd = "37.4979000",
                grade = "SA",
                regionName = "더미시 더미구",
            ),
        )

        val page = assembler.toPage(PageResult(items = listOf(known, missing), totalCnt = 2, pageRows = 20, pageNum = 0))

        assertThat(page.items.map { listOf(it.standardStopId, it.xCrd, it.yCrd, it.salesGrade, it.regionName) }).containsExactly(
            listOf("900000001", "127.0276000", "37.4979000", "SA", "더미시 더미구"),
            listOf("", null, null, null, null),
        )
        verify(exactly = 1) { bookingStopLookupPort.findBookingStops(any()) }
    }

    private fun booking() = PartnerBookingInfo(
        bookingId = UUID.randomUUID(),
        bookingGroupId = UUID.randomUUID(),
        agencyId = agencyId,
        requesterId = requesterId,
        stopId = UUID.randomUUID(),
        arsNo = "90001",
        stopName = "테스트 정류장",
        status = "PENDING",
        desiredStartDate = LocalDate.of(2030, 1, 31),
        contractMonths = 1,
        advertiserName = "테스트 광고주",
        contactName = null,
        contactPhone = null,
        contactEmail = null,
        memo = null,
        createdAt = OffsetDateTime.parse("2030-01-01T00:00:00+09:00"),
        holdExpiresAt = null,
        decisionReason = null,
        confirmation = null,
    )
}
