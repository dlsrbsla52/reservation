package com.media.bus.iam.partner.facade

import com.media.bus.common.exceptions.BusinessException
import com.media.bus.common.result.type.CommonResult
import com.media.bus.iam.audit.AuditAction
import com.media.bus.iam.audit.service.AuditLogService
import com.media.bus.iam.audit.service.AuditLogWriter
import com.media.bus.iam.partner.dto.ConfirmPartnerBookingItem
import com.media.bus.iam.partner.dto.ConfirmPartnerBookingsRequest
import com.media.bus.iam.partner.service.BookingAgency
import com.media.bus.iam.partner.service.BookingAgencyService
import com.media.bus.iam.partner.service.PartnerContextService
import com.media.bus.iam.port.PartnerBookingAdminPort
import com.media.bus.iam.port.StopConfirmLookupPort
import com.media.bus.iam.port.dto.booking.BookingConfirmOutcome
import com.media.bus.iam.port.dto.booking.PartnerBookingInfo
import com.media.bus.iam.port.dto.stop.StopConfirmValueInfo
import com.media.bus.iam.sales.salesCalendarOn
import io.mockk.Runs
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.verify
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import java.math.BigDecimal
import java.time.LocalDate
import java.time.OffsetDateTime
import java.util.*

/** 단가 기준일, 거래 중지일 때의 포트 호출, 감사 기록 여부를 확인한다 */
@DisplayName("부킹 묶음 확정")
class AdminBookingConfirmFacadeTest {

    private val today = LocalDate.of(2030, 1, 31)
    private val bookingPort = mockk<PartnerBookingAdminPort>()
    private val stopConfirmLookupPort = mockk<StopConfirmLookupPort>()
    private val partnerContextService = mockk<PartnerContextService>()
    private val bookingAgencyService = mockk<BookingAgencyService>()
    private val auditLogWriter = mockk<AuditLogWriter>()
    private val facade = AdminBookingConfirmFacade(
        bookingPort,
        stopConfirmLookupPort,
        partnerContextService,
        bookingAgencyService,
        AuditLogService(auditLogWriter),
        salesCalendarOn(today),
    )

    private val adminId = UUID.randomUUID()
    private val groupId = UUID.randomUUID()
    private val booking = booking()

    @Test
    fun `단가는 오늘 날짜로 한 번 읽고 확정하면 그룹과 감사 기록이 남는다`() {
        givenBooking(trading = true)
        every { bookingPort.confirm(adminId, any()) } returns BookingConfirmOutcome.Confirmed(groupId)
        every { auditLogWriter.write(any(), any(), any(), any(), any(), any(), any(), any(), any()) } just Runs

        val response = facade.confirm(adminId, request())

        assertThat(response.confirmed to response.confirmGroupId).isEqualTo(true to groupId)
        assertThat(response.items.single().unitPrice).isEqualTo(BigDecimal("1200"))
        assertThat(response.failures).isEmpty()
        verify(exactly = 0) { partnerContextService.findNames(any()) }
        verify(exactly = 1) { stopConfirmLookupPort.findConfirmValues(setOf(booking.stopId), today) }
        verify(exactly = 0) { bookingPort.checkConfirm(any()) }
        verify(exactly = 1) {
            auditLogWriter.write(adminId, any(), AuditAction.PARTNER_BOOKING_CONFIRM, any(), groupId.toString(), any(), any(), any(), any())
        }
    }

    @Test
    fun `거래 중지된 회사면 미리 확인만 부르고 A0063으로 돌려주며 감사 기록이 없다`() {
        givenBooking(trading = false)
        every { partnerContextService.findNames(emptySet()) } returns emptyMap()
        every { bookingPort.checkConfirm(any()) } returns BookingConfirmOutcome.Confirmed(null)

        val response = facade.confirm(adminId, request())

        assertThat(response.confirmed to response.confirmGroupId).isEqualTo(false to null)
        assertThat(response.failures.map { Triple(it.bookingId, it.stopName, it.errorCode) })
            .containsExactly(Triple(booking.bookingId, booking.stopName, "A0063"))
        verify(exactly = 1) { bookingPort.checkConfirm(any()) }
        verify(exactly = 0) { bookingPort.confirm(any(), any()) }
        verify(exactly = 0) { auditLogWriter.write(any(), any(), any(), any(), any(), any(), any(), any(), any()) }
    }

    @Test
    fun `같은 부킹의 항목이 둘이거나 고르지 않은 부킹의 항목이면 포트를 부르지 않고 400이다`() {
        val duplicated = request(listOf(item(booking.bookingId), item(booking.bookingId)))
        val unknown = request(listOf(item(UUID.randomUUID())))

        listOf(duplicated, unknown).forEach { invalid ->
            assertThatThrownBy { facade.checkConfirm(invalid) }
                .isInstanceOfSatisfying(BusinessException::class.java) { assertThat(it.result).isEqualTo(CommonResult.VALIDATION_FAIL) }
        }
        verify(exactly = 0) { bookingPort.findBookingsByIds(any()) }
    }

    private fun givenBooking(trading: Boolean) {
        every { bookingPort.findBookingsByIds(listOf(booking.bookingId)) } returns listOf(booking)
        every { bookingAgencyService.findByIds(setOf(booking.agencyId)) } returns mapOf(booking.agencyId to BookingAgency("테스트 회사", trading))
        every { stopConfirmLookupPort.findConfirmValues(setOf(booking.stopId), today) } returns mapOf(
            booking.stopId to StopConfirmValueInfo(
                stopId = booking.stopId,
                standardStopId = "100000001",
                arsNo = "01001",
                stopName = booking.stopName,
                grade = "S",
                regionName = null,
                unitPrice = BigDecimal("1200.00"),
                unitPriceSource = "GRADE",
            ),
        )
    }

    private fun request(items: List<ConfirmPartnerBookingItem>? = null) = ConfirmPartnerBookingsRequest(
        bookingIds = listOf(booking.bookingId),
        contractTargetId = UUID.randomUUID(),
        bookingDate = today,
        contractStartDate = today.plusDays(1),
        contractEndDate = today.plusDays(30),
        paymentType = "MONTHLY",
        items = items,
    )

    private fun item(bookingId: UUID) = ConfirmPartnerBookingItem(bookingId, null, null, null, null, null, null)

    private fun booking() = PartnerBookingInfo(
        bookingId = UUID.randomUUID(),
        bookingGroupId = UUID.randomUUID(),
        agencyId = UUID.randomUUID(),
        requesterId = UUID.randomUUID(),
        stopId = UUID.randomUUID(),
        arsNo = "01001",
        stopName = "테스트 정류장",
        status = "APPROVED",
        desiredStartDate = today,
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
