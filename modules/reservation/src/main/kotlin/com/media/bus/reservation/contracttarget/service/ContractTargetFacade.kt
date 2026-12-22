package com.media.bus.reservation.contracttarget.service

import com.media.bus.common.web.wrapper.PageResult
import com.media.bus.reservation.contracttarget.dto.ContractTargetChange
import com.media.bus.reservation.contracttarget.dto.ContractTargetSearchCondition
import com.media.bus.reservation.contracttarget.dto.ContractTargetView
import com.media.bus.reservation.contracttarget.dto.CreateContractTargetCommand
import com.media.bus.reservation.contracttarget.dto.UpdateContractTargetCommand
import java.util.*

/** 계약 대상 Facade. 입력값을 검증하고 사업자등록번호의 하이픈과 빈 문자열을 정리한다 */
class ContractTargetFacade(
    private val contractTargetService: ContractTargetService,
) {

    /** 최근 등록순으로 찾는다 */
    fun search(
        condition: ContractTargetSearchCondition,
        page: Int,
        size: Int,
    ): PageResult<ContractTargetView> = TODO()

    /** 없으면 R0018 */
    fun find(id: UUID): ContractTargetView = TODO()

    /** 이름이나 사업자등록번호가 같은 대상이 있어도 새로 만든다. 값이 형식에 맞지 않으면 400 */
    fun create(adminId: UUID, command: CreateContractTargetCommand): ContractTargetView = TODO()

    /** 없으면 R0018, 값이 형식에 맞지 않으면 400 */
    fun update(
        adminId: UUID,
        id: UUID,
        command: UpdateContractTargetCommand,
    ): ContractTargetChange = TODO()
}
