package com.media.bus.iam.member.facade

import com.media.bus.iam.audit.AuditAction
import com.media.bus.iam.audit.AuditTargetType
import com.media.bus.iam.audit.auditDetail
import com.media.bus.iam.audit.entity.enumerated.AuditActorType
import com.media.bus.iam.audit.service.AuditLogService
import com.media.bus.iam.member.dto.MemberModifyRequest
import com.media.bus.iam.member.service.MemberService
import org.springframework.stereotype.Service
import java.util.*

/** 회원 본인의 계정 변경 Facade. 감사 로그는 서비스의 트랜잭션이 끝나 DB 연결을 돌려준 뒤에 기록한다. */
@Service
class MemberFacade(
    private val memberService: MemberService,
    private val auditLogService: AuditLogService,
) {

    fun modify(memberId: String, request: MemberModifyRequest) {
        memberService.modify(memberId, request)
        record(memberId, AuditAction.MEMBER_MODIFY)
    }

    fun withdraw(memberId: String) {
        memberService.withdraw(memberId)
        record(memberId, AuditAction.MEMBER_WITHDRAW)
    }

    fun deactivate(memberId: String, reason: String) {
        memberService.deactivate(memberId, reason)
        record(memberId, AuditAction.MEMBER_DEACTIVATE, auditDetail("reason" to reason.ifBlank { null }))
    }

    private fun record(
        memberId: String,
        action: String,
        detail: String? = null,
    ) = auditLogService.success(
        actorId = UUID.fromString(memberId),
        actorType = AuditActorType.MEMBER,
        action = action,
        targetType = AuditTargetType.MEMBER,
        targetId = memberId,
        detail = detail,
    )
}
