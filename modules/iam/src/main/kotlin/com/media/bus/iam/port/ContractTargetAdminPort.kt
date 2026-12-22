package com.media.bus.iam.port

import com.media.bus.common.web.wrapper.PageResult
import com.media.bus.iam.port.dto.reservation.ContractTargetChangeInfo
import com.media.bus.iam.port.dto.reservation.ContractTargetCreateCommand
import com.media.bus.iam.port.dto.reservation.ContractTargetInfo
import com.media.bus.iam.port.dto.reservation.ContractTargetUpdateCommand
import java.util.*

/** 계약 대상 관리가 쓰는 reservation 모듈 포트 */
interface ContractTargetAdminPort {

    /** 이름·주소(공백과 영문 대소문자 무시)·사업자등록번호(하이픈 무시)로 찾고 최근 등록순으로 돌려준다. status가 상태 이름이 아니면 400. */
    fun search(
        keyword: String?,
        status: String?,
        page: Int,
        size: Int,
    ): PageResult<ContractTargetInfo>

    /** 없으면 404(R0018). */
    fun find(id: UUID): ContractTargetInfo

    /** 같은 이름·번호가 있어도 새로 만든다. 사업자등록번호가 비어 있지 않고 숫자 10자리가 아니면 400. */
    fun create(adminId: UUID, command: ContractTargetCreateCommand): ContractTargetInfo

    /** 없으면 404(R0018), 값이나 상태 이름이 맞지 않으면 400. */
    fun update(
        adminId: UUID,
        id: UUID,
        command: ContractTargetUpdateCommand,
    ): ContractTargetChangeInfo
}
