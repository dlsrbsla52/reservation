package com.media.bus.app.adapter

import com.media.bus.common.web.wrapper.PageResult
import com.media.bus.iam.port.ContractTargetAdminPort
import com.media.bus.iam.port.dto.reservation.ContractTargetChangeInfo
import com.media.bus.iam.port.dto.reservation.ContractTargetCreateCommand
import com.media.bus.iam.port.dto.reservation.ContractTargetInfo
import com.media.bus.iam.port.dto.reservation.ContractTargetUpdateCommand
import com.media.bus.reservation.contracttarget.dto.ContractTargetSearchCondition
import com.media.bus.reservation.contracttarget.dto.ContractTargetView
import com.media.bus.reservation.contracttarget.dto.CreateContractTargetCommand
import com.media.bus.reservation.contracttarget.dto.UpdateContractTargetCommand
import com.media.bus.reservation.contracttarget.entity.enums.ContractTargetStatus
import com.media.bus.reservation.contracttarget.service.ContractTargetFacade
import org.springframework.stereotype.Component
import java.util.*

/** iam 계약 대상 관리 → reservation 계약 대상 어댑터 */
@Component
class IamContractTargetAdminAdapter(
    private val contractTargetFacade: ContractTargetFacade,
) : ContractTargetAdminPort {

    override fun search(
        keyword: String?,
        status: String?,
        page: Int,
        size: Int,
    ): PageResult<ContractTargetInfo> = callProvider {
        val condition = ContractTargetSearchCondition(keyword, parseOptionalCode(status, ContractTargetStatus::fromName))
        contractTargetFacade.search(condition, page, size).map(::toInfo)
    }

    override fun find(id: UUID): ContractTargetInfo = callProvider { toInfo(contractTargetFacade.find(id)) }

    override fun create(adminId: UUID, command: ContractTargetCreateCommand): ContractTargetInfo = callProvider {
        toInfo(
            contractTargetFacade.create(adminId, CreateContractTargetCommand(command.name, command.businessNo, command.address, command.memo)),
        )
    }

    override fun update(
        adminId: UUID,
        id: UUID,
        command: ContractTargetUpdateCommand,
    ): ContractTargetChangeInfo = callProvider {
        val change = contractTargetFacade.update(
            adminId,
            id,
            UpdateContractTargetCommand(
                name = command.name,
                businessNo = command.businessNo,
                address = command.address,
                memo = command.memo,
                status = parseCode(command.status, ContractTargetStatus::fromName),
            ),
        )
        ContractTargetChangeInfo(toInfo(change.target), change.changedFields)
    }

    private fun toInfo(target: ContractTargetView) = ContractTargetInfo(
        id = target.id,
        name = target.name,
        businessNo = target.businessNo,
        address = target.address,
        memo = target.memo,
        status = target.status.name,
        createdAt = target.createdAt,
    )
}
