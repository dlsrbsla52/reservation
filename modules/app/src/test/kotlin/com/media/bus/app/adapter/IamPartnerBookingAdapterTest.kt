package com.media.bus.app.adapter

import com.media.bus.common.exceptions.BusinessException
import com.media.bus.common.exceptions.ServiceException
import com.media.bus.common.result.type.CommonResult
import com.media.bus.common.web.wrapper.PageResult
import com.media.bus.iam.port.dto.booking.PartnerBookingCreateCommand
import com.media.bus.reservation.booking.dto.BookingBoardRow
import com.media.bus.reservation.booking.dto.BookingBoardStatus
import com.media.bus.reservation.booking.dto.BookingConfirmationView
import com.media.bus.reservation.booking.dto.BookingContactView
import com.media.bus.reservation.booking.dto.BookingHistoryView
import com.media.bus.reservation.booking.dto.BookingQuota
import com.media.bus.reservation.booking.dto.ConfirmNotes
import com.media.bus.reservation.booking.dto.CreatePartnerBookingCommand
import com.media.bus.reservation.booking.dto.PartnerBookingBatch
import com.media.bus.reservation.booking.dto.PartnerBookingDetailView
import com.media.bus.reservation.booking.dto.PartnerBookingItem
import com.media.bus.reservation.booking.dto.PartnerBookingView
import com.media.bus.reservation.booking.dto.SlotState
import com.media.bus.reservation.booking.entity.enums.BookingAction
import com.media.bus.reservation.booking.entity.enums.BookingActorType
import com.media.bus.reservation.booking.entity.enums.UnitPriceSource
import com.media.bus.reservation.booking.service.PartnerBookingFacade
import com.media.bus.reservation.contract.pricing.PaymentPlan
import com.media.bus.reservation.reservation.entity.enums.ReservationStatus
import com.media.bus.reservation.reservation.result.ReservationResult
import io.github.resilience4j.bulkhead.Bulkhead
import io.github.resilience4j.bulkhead.BulkheadFullException
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.springframework.http.HttpStatus
import java.math.BigDecimal
import java.time.LocalDate
import java.time.OffsetDateTime
import java.util.*

/** iam 파트너 API → reservation 파트너 부킹 어댑터 계약 테스트 */
@DisplayName("IamPartnerBookingAdapter")
class IamPartnerBookingAdapterTest {

    private val facade = mockk<PartnerBookingFacade>()
    private val adapter = IamPartnerBookingAdapter(facade)
    private val agencyId = UUID.randomUUID()
    private val requesterId = UUID.randomUUID()
    private val startDate = LocalDate.parse("2027-01-31")
    private val createdAt = OffsetDateTime.parse("2026-12-23T10:00:00+09:00")
    private val holdExpiresAt = OffsetDateTime.parse("2026-12-30T10:00:00+09:00")

    @Test
    fun `신청은 모든 칸을 그대로 넘기고 정류장별 결과를 요청 순서대로 옮긴다`() {
        val stops = listOf(UUID.randomUUID(), UUID.randomUUID())
        val bookingId = UUID.randomUUID()
        val groupId = UUID.randomUUID()
        val command = CreatePartnerBookingCommand(
            agencyId,
            requesterId,
            stops,
            startDate,
            3,
            "더미병원",
            "더미담당",
            "010-0000-0000",
            "dummy@example.com",
            "더미메모",
        )
        every { facade.create(command) } returns PartnerBookingBatch(
            groupId,
            listOf(
                PartnerBookingItem(stops[0], true, bookingId, holdExpiresAt, null, null),
                PartnerBookingItem(stops[1], false, null, null, "R0016", "이미 부킹된 정류장입니다."),
            ),
        )

        val created = adapter.create(
            PartnerBookingCreateCommand(
                agencyId,
                requesterId,
                stops,
                startDate,
                3,
                "더미병원",
                "더미담당",
                "010-0000-0000",
                "dummy@example.com",
                "더미메모",
            ),
        )

        assertThat(created.bookingGroupId).isEqualTo(groupId)
        assertThat(created.results.map { listOf(it.stopId, it.success, it.bookingId, it.holdExpiresAt, it.errorCode, it.message) })
            .containsExactly(
                listOf(stops[0], true, bookingId, holdExpiresAt, null, null),
                listOf(stops[1], false, null, null, "R0016", "이미 부킹된 정류장입니다."),
            )
    }

    @ParameterizedTest
    @CsvSource(
        "R0012|R0012, false",
        "R0015|R0015, false",
        "R0012|R0015, false",
        "R0012|R0016, true",
        "R0015|00270, true",
        "R0015|00100, true",
    )
    fun `모두 없는 정류장이거나 부킹할 수 없는 정류장일 때만 묶음 번호를 비운다`(codes: String, hasGroupId: Boolean) {
        val items = codes.split("|").map { PartnerBookingItem(UUID.randomUUID(), false, null, null, it, "더미 사유") }
        val groupId = UUID.randomUUID()
        every { facade.create(any()) } returns PartnerBookingBatch(groupId, items)

        val created = adapter.create(
            PartnerBookingCreateCommand(
                agencyId,
                requesterId,
                items.map { it.stopId },
                startDate,
                3,
                "더미병원",
                "더미담당",
                "010-0000-0000",
                "dummy@example.com",
                null,
            ),
        )

        assertThat(created.bookingGroupId).isEqualTo(groupId.takeIf { hasGroupId })
        assertThat(created.results.map { it.errorCode }).isEqualTo(codes.split("|"))
    }

    @Test
    fun `정류장 상태는 이름 문자열로 바꾸고 우리 부킹에만 부킹 요약을 붙인다`() {
        val (available, booked, ours) = listOf(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID())
        val bookingId = UUID.randomUUID()
        every { facade.findSlotStates(setOf(available, booked, ours), startDate, agencyId, 6) } returns mapOf(
            available to SlotState.Available,
            booked to SlotState.Booked,
            ours to SlotState.Ours(bookingId, ReservationStatus.CONFIRMED, null),
        )

        val states = adapter.findSlotStates(setOf(available, booked, ours), startDate, agencyId, 6)

        assertThat(states.mapValues { it.value.state }).containsExactlyInAnyOrderEntriesOf(
            mapOf(available to "AVAILABLE", booked to "BOOKED", ours to "OURS"),
        )
        assertThat(states.getValue(available).booking).isNull()
        assertThat(states.getValue(booked).booking).isNull()
        val booking = checkNotNull(states.getValue(ours).booking)
        assertThat(listOf(booking.bookingId, booking.status, booking.holdExpiresAt)).containsExactly(bookingId, "CONFIRMED", null)
    }

    @Test
    fun `정류장이 없으면 제공자를 부르지 않고 빈 맵이다`() {
        val states = adapter.findSlotStates(emptyList(), startDate, agencyId, null)

        assertThat(states).isEmpty()
        verify(exactly = 0) { facade.findSlotStates(any(), any(), any(), any()) }
    }

    @Test
    fun `목록은 상태 이름을 enum으로 바꿔 넘기고 부킹과 확정 정보의 모든 칸을 옮긴다`() {
        val view = bookingView(confirmation = confirmationView())
        every { facade.findPage(agencyId, "더미", ReservationStatus.CONFIRMED, 1, 50) } returns PageResult(listOf(view), 51, 50, 1)

        val page = adapter.findBookings(agencyId, "더미", "CONFIRMED", 1, 50)

        assertThat(listOf(page.totalCnt, page.pageRows.toLong(), page.pageNum.toLong())).containsExactly(51L, 50L, 1L)
        val info = page.items.single()
        assertThat(
            listOf(
                info.bookingId,
                info.bookingGroupId,
                info.agencyId,
                info.requesterId,
                info.stopId,
                info.arsNo,
                info.stopName,
                info.status,
                info.desiredStartDate,
                info.contractMonths,
                info.advertiserName,
                info.contactName,
                info.contactPhone,
                info.contactEmail,
                info.memo,
                info.createdAt,
                info.holdExpiresAt,
                info.decisionReason,
            ),
        ).containsExactly(
            view.bookingId,
            view.bookingGroupId,
            agencyId,
            requesterId,
            view.stopId,
            "01234",
            "더미정류장",
            "CONFIRMED",
            startDate,
            6,
            "더미병원",
            "더미담당",
            "010-0000-0000",
            "dummy@example.com",
            "더미메모",
            createdAt,
            null,
            "더미사유",
        )
        val confirmation = checkNotNull(info.confirmation)
        val source = checkNotNull(view.confirmation)
        assertThat(
            listOf(
                confirmation.groupId,
                confirmation.contractTargetId,
                confirmation.contractTargetName,
                confirmation.bookingDate,
                confirmation.contractStartDate,
                confirmation.contractEndDate,
                confirmation.paymentType,
                confirmation.standardStopId,
                confirmation.arsNo,
                confirmation.stopName,
                confirmation.grade,
                confirmation.unitPrice,
                confirmation.unitPriceSource,
                confirmation.regionName,
            ),
        ).containsExactly(
            source.groupId,
            source.contractTargetId,
            "더미대상",
            source.bookingDate,
            source.contractStartDate,
            source.contractEndDate,
            "LUMP_SUM",
            "123456789",
            "01234",
            "더미정류장",
            "A",
            BigDecimal("1000000"),
            "MANUAL",
            "더미지역",
        )
        assertThat(confirmation.notes.let { listOf(it.creativeNote, it.reportNote, it.replacementNote, it.note) })
            .containsExactly("시안", "보고", "교체", "비고")
    }

    @Test
    fun `상태가 비어 있으면 조건 없이 찾고 상태 이름이 아니면 제공자를 부르지 않고 400이다`() {
        every { facade.findPage(agencyId, null, null, 0, 20) } returns PageResult(listOf(bookingView(confirmation = null)), 1, 20, 0)

        val page = adapter.findBookings(agencyId, null, " ", 0, 20)
        val rejected = assertThrows<BusinessException> { adapter.findBookings(agencyId, null, "DONE", 0, 20) }

        assertThat(page.items.single().confirmation).isNull()
        assertThat(rejected.result).isEqualTo(CommonResult.VALIDATION_FAIL)
        verify(exactly = 1) { facade.findPage(any(), any(), any(), any(), any()) }
    }

    @Test
    fun `상세는 이력의 동작과 상태와 처리한 쪽을 이름 문자열로 옮긴다`() {
        val view = bookingView(confirmation = null)
        val adminId = UUID.randomUUID()
        every { facade.findDetail(agencyId, view.bookingId) } returns PartnerBookingDetailView(
            view,
            listOf(
                BookingHistoryView(
                    BookingAction.REQUESTED,
                    null,
                    ReservationStatus.PENDING,
                    null,
                    holdExpiresAt,
                    BookingActorType.PARTNER,
                    requesterId,
                    createdAt,
                ),
                BookingHistoryView(
                    BookingAction.CONFIRM_REVERTED,
                    ReservationStatus.CONFIRMED,
                    ReservationStatus.APPROVED,
                    "더미사유",
                    null,
                    BookingActorType.ADMIN,
                    adminId,
                    createdAt,
                ),
            ),
        )

        val detail = adapter.findBooking(agencyId, view.bookingId)

        assertThat(detail.booking.bookingId).isEqualTo(view.bookingId)
        assertThat(detail.history.map { listOf(it.action, it.fromStatus, it.toStatus, it.reason, it.holdExpiresAt, it.actorType, it.actorId) })
            .containsExactly(
                listOf("REQUESTED", null, "PENDING", null, holdExpiresAt, "PARTNER", requesterId),
                listOf("CONFIRM_REVERTED", "CONFIRMED", "APPROVED", "더미사유", null, "ADMIN", adminId),
            )
    }

    @Test
    fun `현황판과 한도와 마지막 담당자를 옮기고 담당자가 없으면 null이다`() {
        val stopId = UUID.randomUUID()
        val colleague = UUID.randomUUID()
        val adEndDate = LocalDate.of(2027, 3, 31)
        every { facade.findBoard("더미", agencyId, 0, 20) } returns PageResult(
            listOf(BookingBoardRow(stopId, null, "더미정류장", true, BookingBoardStatus.CONFIRMED, adEndDate)),
            1,
            20,
            0,
        )
        every { facade.findQuota(agencyId) } returns BookingQuota(200, 7)
        every { facade.findLastContact(agencyId, requesterId) } returns BookingContactView(
            "더미담당",
            "010-0000-0000",
            "dummy@example.com",
        )
        every { facade.findLastContact(agencyId, colleague) } returns null

        val board = adapter.findBoard("더미", agencyId, 0, 20).items.single()
        val quota = adapter.findQuota(agencyId)
        val contact = checkNotNull(adapter.findLastContact(agencyId, requesterId))

        assertThat(listOf(board.stopId, board.arsNo, board.stopName, board.ours, board.status, board.adEndDate))
            .containsExactly(stopId, null, "더미정류장", true, "CONFIRMED", adEndDate)
        assertThat(quota.limit to quota.used).isEqualTo(200 to 7L)
        assertThat(listOf(contact.contactName, contact.contactPhone, contact.contactEmail))
            .containsExactly("더미담당", "010-0000-0000", "dummy@example.com")
        assertThat(adapter.findLastContact(agencyId, colleague)).isNull()
    }

    @Test
    fun `제공자의 4xx는 그대로, 5xx는 500 00100, DB 자리 부족은 429 00270으로 바뀐다`() {
        val missing = UUID.randomUUID()
        val pending = UUID.randomUUID()
        val broken = UUID.randomUUID()
        every { facade.cancel(agencyId, requesterId, missing) } throws BusinessException(ReservationResult.BOOKING_NOT_FOUND)
        every { facade.cancel(agencyId, requesterId, pending) } throws BusinessException(ReservationResult.RESERVATION_NOT_CANCELLABLE)
        every { facade.cancel(agencyId, requesterId, broken) } throws ServiceException(CommonResult.SERVICE_ERROR)
        every { facade.findQuota(agencyId) } throws BulkheadFullException.createBulkheadFullException(Bulkhead.ofDefaults("더미"))

        val notFound = assertThrows<BusinessException> { adapter.cancel(agencyId, requesterId, missing) }
        val notCancellable = assertThrows<BusinessException> { adapter.cancel(agencyId, requesterId, pending) }
        val failed = assertThrows<ServiceException> { adapter.cancel(agencyId, requesterId, broken) }
        val full = assertThrows<BusinessException> { adapter.findQuota(agencyId) }

        assertThat(notFound.result to notFound.httpStatus).isEqualTo(ReservationResult.BOOKING_NOT_FOUND to HttpStatus.NOT_FOUND)
        assertThat(notCancellable.result).isEqualTo(ReservationResult.RESERVATION_NOT_CANCELLABLE)
        assertThat(failed.result).isEqualTo(CommonResult.ERROR)
        assertThat(full.result to full.httpStatus).isEqualTo(CommonResult.BULKHEAD_FULL to HttpStatus.TOO_MANY_REQUESTS)
    }

    private fun bookingView(confirmation: BookingConfirmationView?) = PartnerBookingView(
        bookingId = UUID.randomUUID(),
        bookingGroupId = UUID.randomUUID(),
        agencyId = agencyId,
        requesterId = requesterId,
        stopId = UUID.randomUUID(),
        arsNo = "01234",
        stopName = "더미정류장",
        status = if (confirmation == null) ReservationStatus.PENDING else ReservationStatus.CONFIRMED,
        desiredStartDate = startDate,
        contractMonths = 6,
        advertiserName = "더미병원",
        contactName = "더미담당",
        contactPhone = "010-0000-0000",
        contactEmail = "dummy@example.com",
        memo = "더미메모",
        createdAt = createdAt,
        holdExpiresAt = null,
        decisionReason = "더미사유",
        confirmation = confirmation,
    )

    private fun confirmationView() = BookingConfirmationView(
        groupId = UUID.randomUUID(),
        contractTargetId = UUID.randomUUID(),
        contractTargetName = "더미대상",
        bookingDate = LocalDate.parse("2026-12-20"),
        contractStartDate = LocalDate.parse("2027-01-01"),
        contractEndDate = LocalDate.parse("2027-06-30"),
        paymentType = PaymentPlan.LUMP_SUM,
        standardStopId = "123456789",
        arsNo = "01234",
        stopName = "더미정류장",
        grade = "A",
        unitPrice = BigDecimal("1000000"),
        unitPriceSource = UnitPriceSource.MANUAL,
        regionName = "더미지역",
        notes = ConfirmNotes("시안", "보고", "교체", "비고"),
    )
}
