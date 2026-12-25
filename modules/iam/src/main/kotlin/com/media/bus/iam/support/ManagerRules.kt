package com.media.bus.iam.support

import com.media.bus.common.exceptions.BusinessException
import com.media.bus.iam.auth.result.AuthResult
import com.media.bus.iam.member.entity.enumerated.MemberStatus
import com.media.bus.iam.member.service.MemberService
import java.util.*

/** 예약과 계약의 담당자로 지정할 회원이 활성 관리자가 아니면 거절한다 */
fun MemberService.requireActiveManager(managerId: UUID) {
    val manager = findByMemberId(managerId.toString())

    if (!manager.memberType.isAdmin || manager.status != MemberStatus.ACTIVE) {
        throw BusinessException(AuthResult.INVALID_CONTRACT_MANAGER)
    }
}
