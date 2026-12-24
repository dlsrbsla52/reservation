package com.media.bus.iam.admin.facade

import com.media.bus.common.exceptions.BusinessException
import com.media.bus.common.exceptions.NoAuthorizationException
import com.media.bus.common.web.wrapper.PageResult
import com.media.bus.contract.entity.member.MemberType
import com.media.bus.contract.entity.member.Permission
import com.media.bus.contract.security.MemberPrincipal
import com.media.bus.iam.admin.dto.*
import com.media.bus.iam.audit.AuditAction
import com.media.bus.iam.audit.AuditTargetType
import com.media.bus.iam.audit.service.AuditLogService
import com.media.bus.iam.auth.result.AuthResult
import com.media.bus.iam.member.entity.enumerated.MemberStatus
import com.media.bus.iam.member.service.MemberService
import com.media.bus.iam.port.ContractAdminPort
import com.media.bus.iam.port.dto.reservation.AdminValueChange
import com.media.bus.iam.port.dto.reservation.CreateContractRequest
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import java.time.OffsetDateTime
import java.util.*

/** 어드민 매니저 계약 조회 Facade */
@Service
class AdminBusinessContractFacade(
    private val contractAdminPort: ContractAdminPort,
    private val memberService: MemberService,
    private val auditLogService: AuditLogService,
) {

    private val log = LoggerFactory.getLogger(javaClass)

    /** 전체 계약 검색 결과를 IAM 공개 응답으로 변환한다. */
    fun searchContracts(
        memberId: UUID?,
        stopId: UUID?,
        status: String?,
        keyword: String?,
        contractStartFrom: OffsetDateTime?,
        contractStartTo: OffsetDateTime?,
        page: Int,
        size: Int,
    ): PageResult<AdminBusinessContractResponse> =
        contractAdminPort.searchContracts(
            memberId,
            stopId,
            status,
            keyword,
            contractStartFrom,
            contractStartTo,
            page,
            size,
        ).map(AdminBusinessContractResponse::from)

    /** `ContractAdminPort`로 관리자 계약을 생성한다. */
    fun createContract(principal: MemberPrincipal, request: CreateAdminContractRequest): AdminContractResponse {
        val managerId = request.managerId ?: principal.id

        if (managerId != principal.id) {
            if (principal.memberType != MemberType.ADMIN_MASTER) {
                throw NoAuthorizationException()
            }

            val manager = memberService.findByMemberId(managerId.toString())

            if (!manager.memberType.isAdmin || manager.status != MemberStatus.ACTIVE) {
                throw BusinessException(AuthResult.INVALID_CONTRACT_MANAGER)
            }
        }

        val contract = contractAdminPort.createContract(CreateContractRequest.from(request, managerId))
        auditLogService.adminAction(
            principal.id,
            AuditAction.CONTRACT_CREATE,
            AuditTargetType.CONTRACT,
            contract.id,
            "stopId" to contract.stopId,
            "memberId" to contract.memberId,
            "managerId" to managerId,
            "totalAmount" to request.totalAmount?.toPlainString(),
        )

        return AdminContractResponse.from(contract)
    }

    fun updateContractStatus(
        principal: MemberPrincipal,
        contractId: UUID,
        request: UpdateContractStatusRequest,
    ) {
        val change = contractAdminPort.updateContractStatus(
            contractId,
            requiredManagerId(principal),
            request.status,
            request.cancelReason,
        )
        record(principal, AuditAction.CONTRACT_STATUS_CHANGE, contractId, change)
    }

    fun updateContractPaymentStatus(
        principal: MemberPrincipal,
        contractId: UUID,
        request: UpdateContractPaymentStatusRequest,
    ) {
        val change = contractAdminPort.updateContractPaymentStatus(
            contractId,
            requiredManagerId(principal),
            request.paymentStatus,
            request.paidAmount,
            request.paidAt,
        )
        record(principal, AuditAction.CONTRACT_PAYMENT_CHANGE, contractId, change)
    }

    private fun record(
        principal: MemberPrincipal,
        action: String,
        contractId: UUID,
        change: AdminValueChange,
    ) =
        auditLogService.adminChange(principal.id, action, AuditTargetType.CONTRACT, contractId, change.before, change.after)

    private fun requiredManagerId(principal: MemberPrincipal): UUID? =
        principal.id.takeUnless { principal.memberType != MemberType.ADMIN_USER && principal.hasPermission(Permission.MANAGE) }

    /** `ContractAdminPort`로 계약 상세를 조회한다. */
    fun getContractDetail(contractId: UUID): AdminBusinessContractResponse =
        AdminBusinessContractResponse.from(contractAdminPort.getContractDetail(contractId))

    /** 특정 매니저의 계약 목록을 매니저 정보와 함께 페이지 단위로 조회하고, 조회가 끝나면 열람을 남긴다. */
    fun getContractByMemberId(
        requesterId: UUID,
        memberId: UUID,
        page: Int,
        size: Int,
    ): AdminMemberContractListResponse {
        val member = memberService.findByMemberId(memberId.toString())
        val contracts = contractAdminPort.getContractsByMember(memberId, page, size).map(AdminBusinessContractResponse::from)
        auditLogService.adminAction(requesterId, AuditAction.MEMBER_VIEW, AuditTargetType.MEMBER, memberId)
        log.debug(
            "[AdminBusinessContractFacade] 매니저 계약 결합 완료: memberId={}, page={}, size={}, count={}, total={}",
            memberId,
            contracts.pageNum,
            contracts.pageRows,
            contracts.items.size,
            contracts.totalCnt,
        )

        return AdminMemberContractListResponse.of(member, contracts)
    }
}
