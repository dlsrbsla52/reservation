package com.media.bus.app.adapter

import com.media.bus.common.web.wrapper.PageResult
import com.media.bus.iam.port.ContractTargetAdminPort
import com.media.bus.iam.port.dto.reservation.ContractTargetChangeInfo
import com.media.bus.iam.port.dto.reservation.ContractTargetCreateCommand
import com.media.bus.iam.port.dto.reservation.ContractTargetInfo
import com.media.bus.iam.port.dto.reservation.ContractTargetUpdateCommand
import com.media.bus.reservation.contracttarget.service.ContractTargetFacade
import java.util.*

/** iam 계약 대상 관리 → reservation 계약 대상 어댑터. 구현할 때 @Component를 붙인다(지금은 Facade가 빈이 아니다) */
class IamContractTargetAdminAdapter(
    private val contractTargetFacade: ContractTargetFacade,
) : ContractTargetAdminPort {

    override fun search(
        keyword: String?,
        status: String?,
        page: Int,
        size: Int,
    ): PageResult<ContractTargetInfo> = TODO()

    override fun find(id: UUID): ContractTargetInfo = TODO()

    override fun create(adminId: UUID, command: ContractTargetCreateCommand): ContractTargetInfo = TODO()

    override fun update(
        adminId: UUID,
        id: UUID,
        command: ContractTargetUpdateCommand,
    ): ContractTargetChangeInfo = TODO()
}
