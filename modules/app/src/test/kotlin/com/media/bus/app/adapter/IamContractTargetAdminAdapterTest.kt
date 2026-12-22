package com.media.bus.app.adapter

import com.media.bus.common.exceptions.BusinessException
import com.media.bus.common.exceptions.ServiceException
import com.media.bus.common.result.type.CommonResult
import com.media.bus.common.web.wrapper.PageResult
import com.media.bus.iam.port.dto.reservation.ContractTargetCreateCommand
import com.media.bus.iam.port.dto.reservation.ContractTargetUpdateCommand
import com.media.bus.reservation.contracttarget.dto.ContractTargetChange
import com.media.bus.reservation.contracttarget.dto.ContractTargetSearchCondition
import com.media.bus.reservation.contracttarget.dto.ContractTargetView
import com.media.bus.reservation.contracttarget.dto.CreateContractTargetCommand
import com.media.bus.reservation.contracttarget.dto.UpdateContractTargetCommand
import com.media.bus.reservation.contracttarget.entity.enums.ContractTargetStatus
import com.media.bus.reservation.contracttarget.service.ContractTargetFacade
import com.media.bus.reservation.reservation.result.ReservationResult
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.springframework.http.HttpStatus
import java.time.OffsetDateTime
import java.util.*

/** iam → reservation 계약 대상 어댑터 계약 테스트 */
@DisplayName("IamContractTargetAdminAdapter")
class IamContractTargetAdminAdapterTest {

    private val facade = mockk<ContractTargetFacade>()
    private val adapter = IamContractTargetAdminAdapter(facade)
    private val adminId = UUID.randomUUID()
    private val view = ContractTargetView(
        id = UUID.randomUUID(),
        name = "더미 대상",
        businessNo = "1234567890",
        address = "더미 주소",
        memo = "더미 메모",
        status = ContractTargetStatus.INACTIVE,
        createdAt = OffsetDateTime.parse("2026-12-22T10:00:00+09:00"),
    )

    @Test
    fun `검색은 상태 이름을 enum으로 바꿔 넘기고 쪽 정보와 모든 칸을 옮긴다`() {
        val condition = ContractTargetSearchCondition("더미", ContractTargetStatus.INACTIVE)
        every { facade.search(condition, 2, 30) } returns PageResult(listOf(view), 61, 30, 2)

        val page = adapter.search("더미", "INACTIVE", 2, 30)

        assertThat(listOf(page.totalCnt, page.pageRows.toLong(), page.pageNum.toLong())).containsExactly(61L, 30L, 2L)
        val info = page.items.single()
        assertThat(listOf(info.id, info.name, info.businessNo, info.address, info.memo, info.status, info.createdAt))
            .containsExactly(view.id, "더미 대상", "1234567890", "더미 주소", "더미 메모", "INACTIVE", view.createdAt)
    }

    @Test
    fun `상태가 비어 있으면 조건 없이 찾는다`() {
        every { facade.search(ContractTargetSearchCondition(null, null), 0, 20) } returns PageResult(emptyList(), 0, 20, 0)

        val page = adapter.search(null, " ", 0, 20)

        assertThat(page.items).isEmpty()
    }

    @Test
    fun `상태 이름이 아니면 검색과 수정 모두 제공자를 부르지 않고 400이다`() {
        val searchEx = assertThrows<BusinessException> { adapter.search(null, "DELETED", 0, 20) }
        val updateEx = assertThrows<BusinessException> {
            adapter.update(adminId, view.id, ContractTargetUpdateCommand("이름", null, null, null, "DELETED"))
        }

        assertThat(listOf(searchEx.result, updateEx.result)).containsOnly(CommonResult.VALIDATION_FAIL)
        verify(exactly = 0) { facade.search(any(), any(), any()) }
        verify(exactly = 0) { facade.update(any(), any(), any()) }
    }

    @Test
    fun `등록은 받은 값을 그대로 넘기고 정리는 reservation이 한다`() {
        every { facade.create(adminId, CreateContractTargetCommand("이름", "123-45-67890", null, "")) } returns view

        val info = adapter.create(adminId, ContractTargetCreateCommand("이름", "123-45-67890", null, ""))

        assertThat(info.id).isEqualTo(view.id)
    }

    @Test
    fun `수정은 상태를 enum으로 바꿔 넘기고 바뀐 칸 이름을 그대로 돌려준다`() {
        val command = UpdateContractTargetCommand("이름", null, "주소", null, ContractTargetStatus.ACTIVE)
        every { facade.update(adminId, view.id, command) } returns ContractTargetChange(view, listOf("address", "status"))

        val change = adapter.update(adminId, view.id, ContractTargetUpdateCommand("이름", null, "주소", null, "ACTIVE"))

        assertThat(change.changedFields).containsExactly("address", "status")
        assertThat(change.target.status).isEqualTo("INACTIVE")
    }

    @Test
    fun `제공자의 4xx는 그대로 5xx는 500 00100으로 바뀐다`() {
        every { facade.find(view.id) } throws BusinessException(ReservationResult.CONTRACT_TARGET_NOT_FOUND)
        val broken = UUID.randomUUID()
        every { facade.find(broken) } throws ServiceException(CommonResult.SERVICE_ERROR)

        val notFound = assertThrows<BusinessException> { adapter.find(view.id) }
        val failed = assertThrows<ServiceException> { adapter.find(broken) }

        assertThat(notFound.result to notFound.httpStatus).isEqualTo(ReservationResult.CONTRACT_TARGET_NOT_FOUND to HttpStatus.NOT_FOUND)
        assertThat(failed.result).isEqualTo(CommonResult.ERROR)
    }
}
