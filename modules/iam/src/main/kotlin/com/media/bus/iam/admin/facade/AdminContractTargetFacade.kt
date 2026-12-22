package com.media.bus.iam.admin.facade

import com.media.bus.common.web.wrapper.PageResult
import com.media.bus.iam.admin.dto.ContractTarget
import com.media.bus.iam.admin.dto.CreateContractTargetRequest
import com.media.bus.iam.admin.dto.UpdateContractTargetRequest
import java.util.*

/** 계약 대상 관리 Facade. 등록·수정은 대상 ID와 바뀐 칸 이름만 감사 로그에 남긴다(이름·번호·주소·메모 값은 넣지 않는다) */
class AdminContractTargetFacade {

    fun search(
        keyword: String?,
        status: String?,
        page: Int,
        size: Int,
    ): PageResult<ContractTarget> = TODO()

    fun find(id: UUID): ContractTarget = TODO()

    fun create(adminId: UUID, request: CreateContractTargetRequest): ContractTarget = TODO()

    fun update(
        adminId: UUID,
        id: UUID,
        request: UpdateContractTargetRequest,
    ): ContractTarget = TODO()
}
