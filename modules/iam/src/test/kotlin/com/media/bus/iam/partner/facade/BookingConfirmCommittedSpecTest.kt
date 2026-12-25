package com.media.bus.iam.partner.facade

import com.media.bus.iam.audit.AuditAction
import com.media.bus.iam.audit.service.AuditLogService
import com.media.bus.iam.audit.service.AuditLogWriter
import com.media.bus.iam.partner.dto.ConfirmPartnerBookingsRequest
import com.media.bus.iam.partner.dto.UpdatePartnerBookingConfirmRequest
import com.media.bus.iam.partner.service.BookingAgency
import com.media.bus.iam.partner.service.BookingAgencyService
import com.media.bus.iam.partner.service.PartnerContextService
import com.media.bus.iam.port.BookingStopLookupPort
import com.media.bus.iam.port.PartnerBookingAdminPort
import com.media.bus.iam.port.dto.booking.BookingConfirmConflictInfo
import com.media.bus.iam.port.dto.booking.BookingConfirmFailureInfo
import com.media.bus.iam.port.dto.booking.BookingConfirmGroupInfo
import com.media.bus.iam.port.dto.booking.BookingConfirmOutcome
import com.media.bus.iam.port.dto.booking.BookingConfirmUpdateOutcome
import com.media.bus.iam.port.dto.booking.PartnerBookingInfo
import com.media.bus.iam.port.dto.stop.StopConfirmValueInfo
import com.media.bus.iam.sales.salesCalendarOn
import io.github.resilience4j.bulkhead.Bulkhead
import io.github.resilience4j.bulkhead.BulkheadFullException
import io.mockk.every
import io.mockk.mockk
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper
import java.math.BigDecimal
import java.time.LocalDate
import java.time.OffsetDateTime
import java.util.*

/** 커밋된 확정이 회원 이름 조회 때문에 실패로 보이지 않는지, 확정 정보 수정 감사에 부킹일이 남는지 확인한다 */
@DisplayName("부킹 확정 뒤의 응답과 감사 기록")
class BookingConfirmCommittedSpecTest {

    private val today = LocalDate.of(2030, 1, 31)
    private val bookingPort = mockk<PartnerBookingAdminPort>()
    private val bookingStopLookupPort = mockk<BookingStopLookupPort>()
    private val partnerContextService = mockk<PartnerContextService>()
    private val bookingAgencyService = mockk<BookingAgencyService>()
    private val auditLogWriter = mockk<AuditLogWriter>()
    private val facade = AdminBookingConfirmFacade(
        bookingPort,
        bookingStopLookupPort,
        partnerContextService,
        bookingAgencyService,
        AuditLogService(auditLogWriter),
        salesCalendarOn(today),
    )

    private val adminId = UUID.randomUUID()
    private val groupId = UUID.randomUUID()
    private val contractorId = UUID.randomUUID()
    private val contractTargetId = UUID.randomUUID()
    private val booking = booking()
    private val written = mutableListOf<WrittenAudit>()

    init {
        every { auditLogWriter.write(any(), any(), any(), any(), any(), any(), any(), any(), any()) } answers {
            written += WrittenAudit(thirdArg(), arg(4), JsonMapper.shared().readTree(arg<String>(8)))
        }
        every { bookingPort.findBookingsByIds(listOf(booking.bookingId)) } returns listOf(booking)
        every { bookingAgencyService.findByIds(setOf(booking.agencyId)) } returns mapOf(booking.agencyId to BookingAgency("테스트 회사", true))
        every { bookingStopLookupPort.findConfirmValues(setOf(booking.stopId), today) } returns mapOf(booking.stopId to stopValue())
    }

    @Test
    fun `확정에 성공했으면 회원 이름을 조회할 수 없어도 확정으로 응답하고 감사 기록이 남는다`() {
        givenNamesUnavailable()
        every { bookingPort.confirm(adminId, any()) } returns BookingConfirmOutcome.Confirmed(groupId)

        val response = facade.confirm(adminId, confirmRequest())

        assertThat(response.confirmed to response.confirmGroupId).isEqualTo(true to groupId)
        assertThat(response.failures).isEmpty()
        assertThat(written.map { it.action to it.targetId }).containsExactly(AuditAction.PARTNER_BOOKING_CONFIRM to groupId.toString())
    }

    @Test
    fun `미리 확인에 걸린 건이 없으면 회원 이름을 조회할 수 없어도 확정할 수 있다고 응답한다`() {
        givenNamesUnavailable()
        every { bookingPort.checkConfirm(any()) } returns BookingConfirmOutcome.Confirmed(null)

        val response = facade.checkConfirm(confirmRequest())

        assertThat(response.confirmed to response.confirmGroupId).isEqualTo(true to null)
        assertThat(response.failures).isEmpty()
    }

    @Test
    fun `확정 정보 수정에 성공했으면 회원 이름을 조회할 수 없어도 확정으로 응답하고 감사 기록이 남는다`() {
        givenNamesUnavailable()
        every { bookingPort.updateConfirm(adminId, any()) } returns BookingConfirmUpdateOutcome.Updated(groupId, listOf(group(today)))

        val response = facade.updateConfirm(adminId, updateRequest(today))

        assertThat(response.confirmed to response.confirmGroupId).isEqualTo(true to groupId)
        assertThat(response.failures).isEmpty()
        assertThat(written.map { it.action to it.targetId })
            .containsExactly(AuditAction.PARTNER_BOOKING_CONFIRM_UPDATE to groupId.toString())
    }

    @Test
    fun `계약이 겹쳐 실패하면 확정과 미리 확인과 수정 모두 겹친 계약의 회원 이름을 채우고 감사 기록이 없다`() {
        val failures = listOf(overlapFailure())
        every { partnerContextService.findNames(setOf(contractorId)) } returns mapOf(contractorId to "테스트계약자")
        every { bookingPort.confirm(adminId, any()) } returns BookingConfirmOutcome.Rejected(failures)
        every { bookingPort.checkConfirm(any()) } returns BookingConfirmOutcome.Rejected(failures)
        every { bookingPort.updateConfirm(adminId, any()) } returns BookingConfirmUpdateOutcome.Rejected(failures)

        val responses = listOf(
            facade.confirm(adminId, confirmRequest()),
            facade.checkConfirm(confirmRequest()),
            facade.updateConfirm(adminId, updateRequest(today)),
        )

        responses.forEach { response ->
            assertThat(response.confirmed to response.confirmGroupId).isEqualTo(false to null)
            assertThat(response.failures.map { it.bookingId to it.errorCode }).containsExactly(booking.bookingId to "R0008")
            assertThat(response.failures.single().conflicts.map { it.contractorName }).containsExactly("테스트계약자")
        }
        assertThat(written).isEmpty()
    }

    @Test
    fun `부킹일만 바꾸면 수정 감사의 앞뒤 부킹일이 옛 값과 새 값이고 나머지 값은 같다`() {
        val oldDate = today.minusDays(10)
        val previous = group(oldDate)
        every { bookingPort.updateConfirm(adminId, any()) } returns BookingConfirmUpdateOutcome.Updated(groupId, listOf(previous))

        facade.updateConfirm(adminId, updateRequest(today))

        val detail = written.single().detail
        assertThat(detail.path("before").size()).isEqualTo(1)
        assertThat(valuesOf(detail.path("before").get(0))).isEqualTo(groupValues(previous.groupId, oldDate))
        assertThat(valuesOf(detail.path("after"))).isEqualTo(groupValues(groupId, today))
    }

    @Test
    fun `여러 그룹에서 옮겨 오면 수정 감사의 앞 그룹마다 자기 부킹일이 있다`() {
        val previous = listOf(group(today.minusDays(20)), group(today.minusDays(5)))
        every { bookingPort.updateConfirm(adminId, any()) } returns BookingConfirmUpdateOutcome.Updated(groupId, previous)

        facade.updateConfirm(adminId, updateRequest(today))

        val before = written.single().detail.path("before")
        assertThat((0 until before.size()).map { valuesOf(before.get(it)) })
            .containsExactlyElementsOf(previous.map { groupValues(it.groupId, it.bookingDate) })
    }

    private fun givenNamesUnavailable() {
        every { partnerContextService.findNames(any()) } throws
            BulkheadFullException.createBulkheadFullException(Bulkhead.ofDefaults("spec"))
    }

    private fun valuesOf(node: JsonNode): Map<String, String> = node.propertyNames().associateWith { node.path(it).asString() }

    private fun groupValues(id: UUID, bookingDate: LocalDate): Map<String, String> = mapOf(
        "groupId" to id.toString(),
        "contractTargetId" to contractTargetId.toString(),
        "bookingDate" to bookingDate.toString(),
        "contractStartDate" to today.plusDays(1).toString(),
        "contractEndDate" to today.plusDays(30).toString(),
        "paymentType" to "MONTHLY",
    )

    private fun group(bookingDate: LocalDate) = BookingConfirmGroupInfo(
        groupId = UUID.randomUUID(),
        contractTargetId = contractTargetId,
        bookingDate = bookingDate,
        contractStartDate = today.plusDays(1),
        contractEndDate = today.plusDays(30),
        paymentType = "MONTHLY",
    )

    private fun confirmRequest() = ConfirmPartnerBookingsRequest(
        bookingIds = listOf(booking.bookingId),
        contractTargetId = contractTargetId,
        bookingDate = today,
        contractStartDate = today.plusDays(1),
        contractEndDate = today.plusDays(30),
        paymentType = "MONTHLY",
        items = null,
    )

    private fun updateRequest(bookingDate: LocalDate) = UpdatePartnerBookingConfirmRequest(
        bookingIds = listOf(booking.bookingId),
        contractTargetId = contractTargetId,
        bookingDate = bookingDate,
        contractStartDate = today.plusDays(1),
        contractEndDate = today.plusDays(30),
        paymentType = "MONTHLY",
        items = null,
    )

    private fun overlapFailure() = BookingConfirmFailureInfo(
        bookingId = booking.bookingId,
        stopName = booking.stopName,
        errorCode = "R0008",
        message = "겹친 계약이 있습니다.",
        conflicts = listOf(BookingConfirmConflictInfo(UUID.randomUUID(), contractorId, "테스트 계약", today, today.plusDays(10))),
    )

    private fun stopValue() = StopConfirmValueInfo(
        stopId = booking.stopId,
        standardStopId = "100000001",
        arsNo = "01001",
        stopName = booking.stopName,
        grade = "S",
        regionName = null,
        unitPrice = BigDecimal("1200"),
        unitPriceSource = "GRADE",
    )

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

    private data class WrittenAudit(
        val action: String,
        val targetId: String?,
        val detail: JsonNode,
    )
}
