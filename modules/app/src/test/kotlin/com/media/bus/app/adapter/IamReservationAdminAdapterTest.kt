package com.media.bus.app.adapter

import com.media.bus.common.exceptions.BusinessException
import com.media.bus.common.result.type.CommonResult
import com.media.bus.common.web.wrapper.PageResult
import com.media.bus.iam.port.dto.reservation.AdminReservationView
import com.media.bus.iam.port.dto.reservation.AdminValueChange
import com.media.bus.iam.port.dto.reservation.CompleteToContractRequest
import com.media.bus.reservation.reservation.dto.request.AdminReservationSearchCondition
import com.media.bus.reservation.reservation.dto.response.AdminReservationListResponse
import com.media.bus.reservation.reservation.entity.enums.ReservationStatus
import com.media.bus.reservation.reservation.result.ReservationResult
import com.media.bus.reservation.reservation.service.ReservationFacade
import com.media.bus.reservation.support.ValueChange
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

@DisplayName("IamReservationAdminAdapter")
class IamReservationAdminAdapterTest {

    private val reservationFacade = mockk<ReservationFacade>()
    private val adapter = IamReservationAdminAdapter(reservationFacade)
    private val now = OffsetDateTime.parse("2026-11-17T10:00:00+09:00")

    @Test
    fun `예약 검색은 조건과 신청 기간을 그대로 넘기고 모든 칸과 페이지 값을 옮긴다`() {
        val assigneeId = UUID.randomUUID()
        val stopId = UUID.randomUUID()
        val row = AdminReservationListResponse(
            reservationId = UUID.randomUUID(),
            memberId = UUID.randomUUID(),
            stopId = stopId,
            stopNumber = "900000001",
            stopName = "더미 정류장",
            status = ReservationStatus.CONSULTING,
            holdExpiresAt = now.plusDays(7),
            assigneeId = assigneeId,
            consultationRequestedAt = now.minusDays(1),
            desiredContractStartDate = LocalDate.parse("2027-01-01"),
            createdAt = now,
        )
        val condition = AdminReservationSearchCondition(
            status = ReservationStatus.CONSULTING,
            assigneeId = assigneeId,
            stopId = stopId,
            createdFrom = now.minusDays(2),
            createdTo = now,
        )
        every { reservationFacade.searchAdminReservations(condition, -1, 500) } returns PageResult(listOf(row), 101, 100, 0)

        val page = adapter.searchAdminReservations("CONSULTING", assigneeId, stopId, now.minusDays(2), now, -1, 500)

        assertThat(page.items).containsExactly(
            AdminReservationView(
                reservationId = row.reservationId,
                memberId = row.memberId,
                stopId = stopId,
                stopNumber = "900000001",
                stopName = "더미 정류장",
                status = "CONSULTING",
                holdExpiresAt = now.plusDays(7),
                assigneeId = assigneeId,
                consultationRequestedAt = now.minusDays(1),
                desiredContractStartDate = LocalDate.parse("2027-01-01"),
                createdAt = now,
            ),
        )
        assertThat(listOf(page.totalCnt, page.pageRows, page.pageNum)).containsExactly(101L, 100, 0)
    }

    @Test
    fun `잘못된 예약 상태 문자열은 전체 조회로 바뀌지 않고 400 이다`() {
        val ex = assertThrows<BusinessException> { adapter.searchAdminReservations("NOT_A_STATUS", null, null, null, null, 0, 20) }

        assertThat(ex.result).isEqualTo(CommonResult.VALIDATION_FAIL)
        verify(exactly = 0) { reservationFacade.searchAdminReservations(any(), any(), any()) }
    }

    @Test
    fun `예약 상태 변경은 문자열을 enum 으로 바꿔 Facade 에 넘긴다(선점 캐시 해제는 Facade 가 맡음)`() {
        val id = UUID.randomUUID()
        val change = ValueChange(before = mapOf("status" to "PENDING"), after = mapOf("status" to "CANCELLED"))
        every { reservationFacade.updateReservationStatus(id, ReservationStatus.CANCELLED, "메모") } returns change

        val result = adapter.updateReservationStatus(id, "CANCELLED", "메모")

        assertThat(result).isEqualTo(AdminValueChange(change.before, change.after))

        verify(exactly = 1) { reservationFacade.updateReservationStatus(id, ReservationStatus.CANCELLED, "메모") }
    }

    @Test
    fun `계약 전환에서 제공자의 404도 그대로 전달한다`() {
        val notFound = BusinessException(ReservationResult.STOP_NOT_FOUND)
        every { reservationFacade.completeReservationToContract(any(), any()) } throws notFound
        val request = CompleteToContractRequest("계약", BigDecimal.TEN, null, "MONTHLY", "CASH", now, now, null)

        val ex = assertThrows<BusinessException> { adapter.completeReservationToContract(UUID.randomUUID(), request) }

        assertThat(ex).isSameAs(notFound)
        assertThat(ex.httpStatus).isEqualTo(HttpStatus.NOT_FOUND)
    }

    @Test
    fun `계약 전환의 잘못된 납부 주기는 400 이고 Facade 를 부르지 않는다`() {
        val request = CompleteToContractRequest("계약", BigDecimal.TEN, null, "WEEKLY", "BANK_TRANSFER", now, now, null)

        assertThrows<BusinessException> { adapter.completeReservationToContract(UUID.randomUUID(), request) }

        verify(exactly = 0) { reservationFacade.completeReservationToContract(any(), any()) }
    }
}
