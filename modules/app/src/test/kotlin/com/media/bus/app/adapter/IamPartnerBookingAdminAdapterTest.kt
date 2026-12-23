package com.media.bus.app.adapter

import com.media.bus.common.exceptions.BusinessException
import com.media.bus.common.exceptions.ServiceException
import com.media.bus.common.result.type.CommonResult
import com.media.bus.common.web.wrapper.PageResult
import com.media.bus.iam.port.dto.booking.BookingConfirmCommand
import com.media.bus.iam.port.dto.booking.BookingConfirmConflictInfo
import com.media.bus.iam.port.dto.booking.BookingConfirmFailureInfo
import com.media.bus.iam.port.dto.booking.BookingConfirmGroupInfo
import com.media.bus.iam.port.dto.booking.BookingConfirmItemCommand
import com.media.bus.iam.port.dto.booking.BookingConfirmNotesInfo
import com.media.bus.iam.port.dto.booking.BookingConfirmOutcome
import com.media.bus.iam.port.dto.booking.BookingConfirmOverrideCommand
import com.media.bus.iam.port.dto.booking.BookingConfirmUpdateCommand
import com.media.bus.iam.port.dto.booking.BookingConfirmUpdateOutcome
import com.media.bus.iam.port.dto.booking.BookingConfirmationInfo
import com.media.bus.iam.port.dto.booking.PartnerBookingSearch
import com.media.bus.reservation.booking.dto.BookingConfirmGroupView
import com.media.bus.reservation.booking.dto.BookingConfirmationView
import com.media.bus.reservation.booking.dto.ConfirmBookingsCommand
import com.media.bus.reservation.booking.dto.ConfirmConflict
import com.media.bus.reservation.booking.dto.ConfirmFailure
import com.media.bus.reservation.booking.dto.ConfirmItemCommand
import com.media.bus.reservation.booking.dto.ConfirmNotes
import com.media.bus.reservation.booking.dto.ConfirmOverrideCommand
import com.media.bus.reservation.booking.dto.ConfirmResult
import com.media.bus.reservation.booking.dto.ConfirmUpdateResult
import com.media.bus.reservation.booking.dto.PartnerBookingSearchCondition
import com.media.bus.reservation.booking.dto.PartnerBookingView
import com.media.bus.reservation.booking.dto.UpdateConfirmCommand
import com.media.bus.reservation.booking.entity.enums.UnitPriceSource
import com.media.bus.reservation.booking.service.PartnerBookingFacade
import com.media.bus.reservation.contract.pricing.PaymentPlan
import com.media.bus.reservation.reservation.entity.enums.ReservationStatus
import com.media.bus.reservation.reservation.result.ReservationResult
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.springframework.http.HttpStatus
import java.math.BigDecimal
import java.time.LocalDate
import java.time.OffsetDateTime
import java.util.*

/** iam 부킹 관리 → reservation 파트너 부킹 Facade 어댑터 계약 테스트 */
@DisplayName("IamPartnerBookingAdminAdapter")
class IamPartnerBookingAdminAdapterTest {

    private val facade = mockk<PartnerBookingFacade>()
    private val adapter = IamPartnerBookingAdminAdapter(facade)
    private val adminId = UUID.randomUUID()
    private val bookingId = UUID.randomUUID()
    private val groupId = UUID.randomUUID()
    private val targetId = UUID.randomUUID()
    private val start = LocalDate.of(2030, 4, 1)
    private val end = LocalDate.of(2030, 5, 31)
    private val bookingDate = LocalDate.of(2030, 3, 20)

    @Test
    fun `검색은 상태 이름을 enum으로 바꾸고 종료일 지남이 없으면 거짓으로 넘기며 확정 정보의 모든 칸을 옮긴다`() {
        val condition = PartnerBookingSearchCondition(
            ReservationStatus.CONFIRMED,
            null,
            null,
            "더미",
            start,
            end,
            groupId,
            false,
        )
        every { facade.searchForAdmin(condition, 1, 30) } returns PageResult(listOf(view()), 31, 30, 1)

        val page = adapter.search(PartnerBookingSearch("CONFIRMED", null, null, "더미", start, end, groupId, null), 1, 30)

        val info = page.items.single()
        assertThat(listOf(page.totalCnt, page.pageRows.toLong(), page.pageNum.toLong())).containsExactly(31L, 30L, 1L)
        assertThat(listOf(info.status, info.contractMonths, info.advertiserName, info.contactName, info.contactPhone, info.contactEmail))
            .containsExactly("CONFIRMED", 2, "더미병원", "더미담당", "02-0000-0000", "dummy@example.com")
        assertThat(info.confirmation).isEqualTo(
            BookingConfirmationInfo(
                groupId,
                targetId,
                "더미 대상",
                bookingDate,
                start,
                end,
                "LUMP_SUM",
                "900000001",
                "90001",
                "더미 정류장",
                "SA",
                BigDecimal("123000.00"),
                "STOP",
                "더미시",
                BookingConfirmNotesInfo("시안", null, "교체", null),
            ),
        )
    }

    @Test
    fun `상태 이름이 아니면 제공자를 부르지 않고 400이다`() {
        val failed = assertThrows<BusinessException> {
            adapter.search(PartnerBookingSearch("UNKNOWN", null, null, null, null, null, null, null), 0, 20)
        }

        assertThat(failed.result).isEqualTo(CommonResult.VALIDATION_FAIL)
        verify(exactly = 0) { facade.searchForAdmin(any(), any(), any()) }
    }

    @Test
    fun `확정 명령은 납부 방식과 단가 출처를 enum으로 바꿔 넘기고 실패와 겹친 계약을 칸마다 옮긴다`() {
        val contractId = UUID.randomUUID()
        val memberId = UUID.randomUUID()
        val expected = ConfirmBookingsCommand(
            listOf(bookingId),
            targetId,
            bookingDate,
            start,
            end,
            PaymentPlan.MONTHLY,
            listOf(
                ConfirmItemCommand(
                    bookingId,
                    "900000001",
                    "90001",
                    "더미 정류장",
                    "SA",
                    BigDecimal("123000"),
                    UnitPriceSource.GRADE,
                    "더미시",
                    ConfirmNotes("시안", "보고", null, "비고"),
                ),
            ),
        )
        val conflict = ConfirmConflict(contractId, memberId, "더미 계약", start, end)
        every { facade.checkConfirm(expected) } returns ConfirmResult.Rejected(
            listOf(ConfirmFailure(bookingId, "더미 정류장", "R0008", "넣은 기간에 이미 계약이 있습니다.", listOf(conflict))),
        )

        val outcome = adapter.checkConfirm(command("MONTHLY", "GRADE"))

        assertThat(outcome).isEqualTo(
            BookingConfirmOutcome.Rejected(
                listOf(
                    BookingConfirmFailureInfo(
                        bookingId,
                        "더미 정류장",
                        "R0008",
                        "넣은 기간에 이미 계약이 있습니다.",
                        listOf(BookingConfirmConflictInfo(contractId, memberId, "더미 계약", start, end)),
                    ),
                ),
            ),
        )
    }

    @Test
    fun `확정과 확정 정보 수정은 납부 방식이나 단가 출처가 이름이 아니면 제공자를 부르지 않고 400이다`() {
        val update = BookingConfirmUpdateCommand(listOf(bookingId), targetId, bookingDate, start, end, "WEEKLY", emptyList())

        val failures = listOf(
            assertThrows<BusinessException> { adapter.confirm(adminId, command("WEEKLY", "GRADE")) },
            assertThrows<BusinessException> { adapter.confirm(adminId, command("MONTHLY", "UNKNOWN")) },
            assertThrows<BusinessException> { adapter.updateConfirm(adminId, update) },
        )

        assertThat(failures.map { it.result }).containsOnly(CommonResult.VALIDATION_FAIL)
        verify(exactly = 0) { facade.confirm(any(), any()) }
        verify(exactly = 0) { facade.updateConfirm(any(), any()) }
    }

    @Test
    fun `확정 정보 수정은 덮을 단가와 지역을 넘기고 새 그룹과 앞 그룹을 옮긴다`() {
        val previous = UUID.randomUUID()
        val expected = UpdateConfirmCommand(
            listOf(bookingId),
            targetId,
            bookingDate,
            start,
            end,
            PaymentPlan.LUMP_SUM,
            listOf(ConfirmOverrideCommand(bookingId, BigDecimal("190000"), "고친 지역")),
        )
        every { facade.updateConfirm(adminId, expected) } returns ConfirmUpdateResult.Updated(
            groupId,
            listOf(BookingConfirmGroupView(previous, targetId, bookingDate, start, end, PaymentPlan.MONTHLY)),
        )

        val outcome = adapter.updateConfirm(
            adminId,
            BookingConfirmUpdateCommand(
                listOf(bookingId),
                targetId,
                bookingDate,
                start,
                end,
                "LUMP_SUM",
                listOf(BookingConfirmOverrideCommand(bookingId, BigDecimal("190000"), "고친 지역")),
            ),
        )

        assertThat(outcome).isEqualTo(
            BookingConfirmUpdateOutcome.Updated(
                groupId,
                listOf(BookingConfirmGroupInfo(previous, targetId, bookingDate, start, end, "MONTHLY")),
            ),
        )
    }

    @Test
    fun `부킹 묶음 조회는 빈 입력이면 제공자를 부르지 않는다`() {
        every { facade.findByIds(listOf(bookingId)) } returns listOf(view())

        val found = adapter.findBookingsByIds(listOf(bookingId))
        val empty = adapter.findBookingsByIds(emptyList())

        assertThat(found.map { it.bookingId } to empty).isEqualTo(listOf(bookingId) to emptyList<Any>())
        verify(exactly = 1) { facade.findByIds(any()) }
    }

    @Test
    fun `제공자의 4xx는 그대로 5xx는 500 00100으로 바뀐다`() {
        val broken = UUID.randomUUID()
        every { facade.approve(adminId, bookingId, null) } throws BusinessException(ReservationResult.RESERVATION_INVALID_STATE_TRANSITION)
        every { facade.approve(adminId, broken, null) } throws ServiceException(CommonResult.SERVICE_ERROR)

        val refused = assertThrows<BusinessException> { adapter.approve(adminId, bookingId, null) }
        val failed = assertThrows<ServiceException> { adapter.approve(adminId, broken, null) }

        assertThat(refused.result to refused.httpStatus)
            .isEqualTo(ReservationResult.RESERVATION_INVALID_STATE_TRANSITION to HttpStatus.BAD_REQUEST)
        assertThat(failed.result).isEqualTo(CommonResult.ERROR)
    }

    private fun command(paymentType: String, unitPriceSource: String) = BookingConfirmCommand(
        listOf(bookingId),
        targetId,
        bookingDate,
        start,
        end,
        paymentType,
        listOf(
            BookingConfirmItemCommand(
                bookingId,
                "900000001",
                "90001",
                "더미 정류장",
                "SA",
                BigDecimal("123000"),
                unitPriceSource,
                "더미시",
                BookingConfirmNotesInfo("시안", "보고", null, "비고"),
            ),
        ),
    )

    private fun view() = PartnerBookingView(
        bookingId = bookingId,
        bookingGroupId = UUID.randomUUID(),
        agencyId = UUID.randomUUID(),
        requesterId = UUID.randomUUID(),
        stopId = UUID.randomUUID(),
        arsNo = "90001",
        stopName = "더미 정류장",
        status = ReservationStatus.CONFIRMED,
        desiredStartDate = start,
        contractMonths = 2,
        advertiserName = "더미병원",
        contactName = "더미담당",
        contactPhone = "02-0000-0000",
        contactEmail = "dummy@example.com",
        memo = null,
        createdAt = OffsetDateTime.parse("2030-03-01T10:00:00+09:00"),
        holdExpiresAt = null,
        decisionReason = null,
        confirmation = BookingConfirmationView(
            groupId,
            targetId,
            "더미 대상",
            bookingDate,
            start,
            end,
            PaymentPlan.LUMP_SUM,
            "900000001",
            "90001",
            "더미 정류장",
            "SA",
            BigDecimal("123000.00"),
            UnitPriceSource.STOP,
            "더미시",
            ConfirmNotes("시안", null, "교체", null),
        ),
    )
}
