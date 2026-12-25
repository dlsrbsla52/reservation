package com.media.bus.app.adapter

import com.media.bus.common.exceptions.BusinessException
import com.media.bus.common.result.type.CommonResult
import com.media.bus.common.web.wrapper.PageResult
import com.media.bus.iam.port.dto.reservation.CreateContractRequest
import com.media.bus.reservation.contract.dto.request.AdminContractSearchCondition
import com.media.bus.reservation.contract.dto.response.AdminContractView
import com.media.bus.reservation.contract.entity.enums.ContractStatus
import com.media.bus.reservation.contract.entity.enums.PaymentCycle
import com.media.bus.reservation.contract.result.ContractResult
import com.media.bus.reservation.contract.service.InternalContractFacade
import com.media.bus.reservation.reservation.result.ReservationResult
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.springframework.http.HttpStatus
import java.math.BigDecimal
import java.time.OffsetDateTime
import java.util.*

@DisplayName("IamContractAdminAdapter")
class IamContractAdminAdapterTest {

    private val contractFacade = mockk<InternalContractFacade>()
    private val adapter = IamContractAdminAdapter(contractFacade)
    private val now = OffsetDateTime.parse("2026-11-17T10:00:00+09:00")

    @Test
    fun `잘못된 계약 상태 문자열은 전체 조회로 바뀌지 않고 400 이다`() {
        val ex = assertThrows<BusinessException> {
            adapter.searchContracts(null, null, "NOT_A_STATUS", null, null, null, 0, 20)
        }

        assertThat(ex.result).isEqualTo(CommonResult.VALIDATION_FAIL)
        verify(exactly = 0) { contractFacade.searchContracts(any(), any(), any()) }
    }

    @Test
    fun `계약 검색은 상태를 enum 으로 넘기고 응답 enum 을 이름 문자열로 바꾼다`() {
        val condition = slot<AdminContractSearchCondition>()
        every { contractFacade.searchContracts(capture(condition), 0, 20) } returns PageResult(listOf(contractView()), 1, 20, 0)

        val page = adapter.searchContracts(null, null, "ACTIVE", null, null, null, 0, 20)

        assertThat(condition.captured.status).isEqualTo(ContractStatus.ACTIVE)
        assertThat(page.items.single().status).isEqualTo("ACTIVE")
        assertThat(page.items.single().paymentCycle).isEqualTo("MONTHLY")
        assertThat(page.items.single().paymentMethod).isNull()
    }

    @Test
    fun `계약 검색과 회원별 조회는 페이지 값을 고치지 않고 넘기고 제공자가 정한 페이지 값을 돌려준다`() {
        val memberId = UUID.randomUUID()
        every { contractFacade.searchContracts(any(), -1, 500) } returns PageResult(listOf(contractView()), 101, 100, 0)
        every { contractFacade.getContractsByMemberId(memberId, -1, 500) } returns PageResult(listOf(contractView()), 102, 100, 0)

        val searched = adapter.searchContracts(null, null, null, null, null, null, -1, 500)
        val byMember = adapter.getContractsByMember(memberId, -1, 500)

        assertThat(listOf(searched.totalCnt, searched.pageRows, searched.pageNum)).containsExactly(101L, 100, 0)
        assertThat(listOf(byMember.totalCnt, byMember.pageRows, byMember.pageNum)).containsExactly(102L, 100, 0)
        assertThat(byMember.items.single().status).isEqualTo("ACTIVE")
    }

    @Test
    fun `계약 검색 조건을 제공자가 거절하면 그 코드를 그대로 전달한다`() {
        val tooLong = BusinessException(ContractResult.CONTRACT_KEYWORD_TOO_LONG)
        every { contractFacade.searchContracts(any(), any(), any()) } throws tooLong

        val ex = assertThrows<BusinessException> { adapter.searchContracts(null, null, null, "a".repeat(101), null, null, 0, 20) }

        assertThat(ex).isSameAs(tooLong)
        assertThat(ex.httpStatus).isEqualTo(HttpStatus.BAD_REQUEST)
    }

    @Test
    fun `제공자의 404는 500 으로 바꾸지 않고 그대로 전달한다`() {
        val notFound = BusinessException(ReservationResult.STOP_NOT_FOUND)
        every { contractFacade.createContract(any()) } throws notFound
        val request = CreateContractRequest(
            UUID.randomUUID(), "계약", BigDecimal.TEN, null, "MONTHLY", "CARD", null, null, now, now.plusMonths(1), null, null,
        )

        val ex = assertThrows<BusinessException> { adapter.createContract(request) }

        assertThat(ex).isSameAs(notFound)
        assertThat(ex.httpStatus).isEqualTo(HttpStatus.NOT_FOUND)
    }

    private fun contractView() = AdminContractView(
        UUID.randomUUID(), UUID.randomUUID(), "1", "역", null, "계약", ContractStatus.ACTIVE, now, now,
        BigDecimal.TEN, null, PaymentCycle.MONTHLY, null, null, null, null, now,
    )
}
