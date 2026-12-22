package com.media.bus.iam.admin.facade

import com.media.bus.common.web.wrapper.PageResult
import com.media.bus.iam.admin.dto.ContractTarget
import com.media.bus.iam.admin.dto.CreateContractTargetRequest
import com.media.bus.iam.admin.dto.UpdateContractTargetRequest
import com.media.bus.iam.audit.AuditAction
import com.media.bus.iam.audit.AuditTargetType
import com.media.bus.iam.audit.service.AuditLogService
import com.media.bus.iam.port.ContractTargetAdminPort
import com.media.bus.iam.port.dto.reservation.ContractTargetCreateCommand
import com.media.bus.iam.port.dto.reservation.ContractTargetInfo
import com.media.bus.iam.port.dto.reservation.ContractTargetUpdateCommand
import org.springframework.stereotype.Service
import java.util.*

/** 계약 대상 관리 Facade. 등록·수정은 대상 ID와 바뀐 칸 이름만 감사 로그에 남긴다(이름·번호·주소·메모 값은 넣지 않는다) */
@Service
class AdminContractTargetFacade(
    private val contractTargetAdminPort: ContractTargetAdminPort,
    private val auditLogService: AuditLogService,
) {

    fun search(
        keyword: String?,
        status: String?,
        page: Int,
        size: Int,
    ): PageResult<ContractTarget> = contractTargetAdminPort.search(keyword, status, page, size).map(::toResponse)

    fun find(id: UUID): ContractTarget = toResponse(contractTargetAdminPort.find(id))

    fun create(adminId: UUID, request: CreateContractTargetRequest): ContractTarget {
        val created = contractTargetAdminPort.create(
            adminId,
            ContractTargetCreateCommand(request.name, request.businessNo, request.address, request.memo),
        )
        auditLogService.adminAction(adminId, AuditAction.CONTRACT_TARGET_CREATE, AuditTargetType.CONTRACT_TARGET, created.id)

        return toResponse(created)
    }

    /** 바뀐 칸이 없으면 감사 로그를 남기지 않는다 */
    fun update(
        adminId: UUID,
        id: UUID,
        request: UpdateContractTargetRequest,
    ): ContractTarget {
        val change = contractTargetAdminPort.update(
            adminId,
            id,
            ContractTargetUpdateCommand(request.name, request.businessNo, request.address, request.memo, request.status),
        )

        if (change.changedFields.isNotEmpty()) {
            auditLogService.adminAction(
                adminId,
                AuditAction.CONTRACT_TARGET_CHANGE,
                AuditTargetType.CONTRACT_TARGET,
                change.target.id,
                "changedFields" to change.changedFields,
            )
        }

        return toResponse(change.target)
    }

    private fun toResponse(target: ContractTargetInfo) = ContractTarget(
        id = target.id,
        name = target.name,
        businessNo = target.businessNo,
        address = target.address,
        memo = target.memo,
        status = target.status,
        createdAt = target.createdAt,
    )
}
