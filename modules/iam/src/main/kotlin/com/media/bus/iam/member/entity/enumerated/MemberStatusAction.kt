package com.media.bus.iam.member.entity.enumerated

import com.media.bus.common.entity.common.BaseEnum
import com.media.bus.common.exceptions.BusinessException
import com.media.bus.common.result.Result
import com.media.bus.common.result.type.CommonResult
import com.media.bus.iam.auth.result.AuthResult

/** 회원 상태를 바꾸는 동작. 허용하는 지금 상태, 결과 상태, 거절 코드를 정한다 */
enum class MemberStatusAction(
    override val displayName: String,
    val from: Set<MemberStatus>,
    val to: MemberStatus,
    val rejection: Result,
) : BaseEnum {
    SUSPEND("정지", setOf(MemberStatus.ACTIVE, MemberStatus.INACTIVE), MemberStatus.SUSPENDED, AuthResult.MEMBER_NOT_ACTIVE),
    UNSUSPEND("정지 해제", setOf(MemberStatus.SUSPENDED), MemberStatus.ACTIVE, AuthResult.MEMBER_NOT_SUSPENDED),
    DEACTIVATE("비활성화", setOf(MemberStatus.ACTIVE), MemberStatus.INACTIVE, AuthResult.MEMBER_NOT_ACTIVE),
    REACTIVATE("재활성화", setOf(MemberStatus.INACTIVE), MemberStatus.ACTIVE, CommonResult.ACCOUNT_NOT_INACTIVE_FAIL),
    WITHDRAW(
        "탈퇴",
        setOf(MemberStatus.ACTIVE, MemberStatus.INACTIVE, MemberStatus.SUSPENDED),
        MemberStatus.WITHDRAWN,
        AuthResult.MEMBER_NOT_ACTIVE,
    ),
    ;

    /** 지금 상태에서 할 수 없는 동작이면 거절한다 */
    fun requireAllowed(current: MemberStatus) {
        if (current !in from) throw BusinessException(rejection)
    }

    companion object {

        fun fromName(name: String): MemberStatusAction? = BaseEnum.fromName<MemberStatusAction>(name)
    }
}
