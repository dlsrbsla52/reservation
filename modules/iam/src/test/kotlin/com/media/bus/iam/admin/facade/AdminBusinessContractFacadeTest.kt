package com.media.bus.iam.admin.facade

import com.media.bus.common.exceptions.NoAuthorizationException
import com.media.bus.common.exceptions.ServiceException
import com.media.bus.common.result.type.CommonResult
import com.media.bus.contract.entity.member.MemberType
import com.media.bus.contract.entity.member.Permission
import com.media.bus.contract.security.LoginSite
import com.media.bus.contract.security.MemberPrincipal
import com.media.bus.iam.admin.dto.CreateAdminContractRequest
import com.media.bus.iam.audit.service.AuditLogService
import com.media.bus.iam.member.entity.enumerated.MemberStatus
import com.media.bus.iam.member.service.MemberService
import com.media.bus.iam.port.ContractAdminPort
import com.media.bus.iam.port.dto.reservation.ContractView
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.time.OffsetDateTime
import java.util.*

class AdminBusinessContractFacadeTest {

    private val port = mockk<ContractAdminPort>()
    private val memberService = mockk<MemberService>()
    private val auditLogService = mockk<AuditLogService>(relaxUnitFun = true)
    private val facade = AdminBusinessContractFacade(port, memberService, auditLogService)
    private val admin = MemberPrincipal(
        UUID.randomUUID(),
        MemberType.ADMIN_USER,
        true,
        setOf(Permission.WRITE),
        LoginSite.ADMIN,
    )
    private val request = CreateAdminContractRequest(
        stopId = UUID.randomUUID(),
        contractName = "광고 계약",
        totalAmount = null,
        payAmount = null,
        paymentCycle = "MONTHLY",
        paymentMethod = "CARD",
        memberId = UUID.randomUUID(),
        note = null,
        contractStartDate = OffsetDateTime.parse("2027-01-01T00:00:00+09:00"),
        contractEndDate = null,
        durationMonths = 1,
    )

    @Test
    fun `일반 관리자가 등록하면 로그인 계정이 담당자가 된다`() {
        every { port.createContract(any()) } returns contractView()

        facade.createContract(admin, request)

        verify(exactly = 1) {
            port.createContract(match { it.managerId == admin.id && it.memberId == request.memberId })
        }
    }

    @Test
    fun `일반 관리자는 다른 담당자를 지정할 수 없다`() {
        assertThrows<NoAuthorizationException> {
            facade.createContract(admin, request.copy(managerId = UUID.randomUUID()))
        }

        verify(exactly = 0) { port.createContract(any()) }
    }

    @Test
    fun `마스터는 활성 관리자를 담당자로 지정할 수 있다`() {
        val managerId = UUID.randomUUID()
        every { memberService.findByMemberId(managerId.toString()) } returns mockk {
            every { memberType } returns MemberType.ADMIN_USER
            every { status } returns MemberStatus.ACTIVE
        }
        every { port.createContract(any()) } returns contractView()

        facade.createContract(admin.copy(memberType = MemberType.ADMIN_MASTER), request.copy(managerId = managerId))

        verify(exactly = 1) { port.createContract(match { it.managerId == managerId }) }
    }

    @Test
    fun `회원별 계약 조회가 실패하면 열람을 남기지 않는다`() {
        val memberId = UUID.randomUUID()
        val failure = ServiceException(CommonResult.ERROR)
        every { memberService.findByMemberId(memberId.toString()) } returns mockk()
        every { port.getContractsByMember(memberId, 0, 20) } throws failure

        val thrown = assertThrows<ServiceException> { facade.getContractByMemberId(admin.id, memberId, 0, 20) }

        assertThat(thrown).isSameAs(failure)
        verify(exactly = 0) { auditLogService.adminAction(any(), any(), any(), any(), *anyVararg()) }
    }

    private fun contractView() = ContractView(
        id = UUID.randomUUID(),
        stopId = request.stopId,
        stopNumber = null,
        stopName = null,
        memberId = request.memberId,
        contractName = request.contractName,
        status = "PENDING",
        contractStartDate = request.contractStartDate,
        contractEndDate = request.contractStartDate.plusMonths(1),
        createdAt = request.contractStartDate,
    )
}
