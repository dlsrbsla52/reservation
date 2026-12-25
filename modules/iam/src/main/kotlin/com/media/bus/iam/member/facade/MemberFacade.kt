package com.media.bus.iam.member.facade

import com.media.bus.contract.security.MemberPrincipal
import com.media.bus.iam.audit.AuditAction
import com.media.bus.iam.audit.AuditTargetType
import com.media.bus.iam.audit.auditDetail
import com.media.bus.iam.audit.entity.enumerated.AuditActorType
import com.media.bus.iam.audit.service.AuditLogService
import com.media.bus.iam.auth.service.MemberVerificationStore
import com.media.bus.iam.auth.session.LoginSessionService
import com.media.bus.iam.member.dto.MemberModifyRequest
import com.media.bus.iam.member.service.MemberService
import com.media.bus.iam.support.cleanUpAfterCommit
import org.springframework.stereotype.Service
import java.util.*

/** 회원 본인의 계정 변경 Facade. 감사 로그는 서비스의 트랜잭션이 끝나 DB 연결을 돌려준 뒤에 기록한다. */
@Service
class MemberFacade(
    private val memberService: MemberService,
    private val loginSessionService: LoginSessionService,
    private val memberVerificationStore: MemberVerificationStore,
    private val auditLogService: AuditLogService,
) {

    fun modify(member: MemberPrincipal, request: MemberModifyRequest) {
        memberService.modify(member.id, request)
        record(member, AuditAction.MEMBER_MODIFY)
    }

    fun withdraw(member: MemberPrincipal) {
        memberService.withdraw(member.id)
        record(member, AuditAction.MEMBER_WITHDRAW)
        endLogin(member.id, "탈퇴")
    }

    fun deactivate(member: MemberPrincipal, reason: String) {
        memberService.deactivate(member.id, reason)
        record(member, AuditAction.MEMBER_DEACTIVATE, auditDetail("reason" to reason.ifBlank { null }))
        endLogin(member.id, "비활성화")
    }

    /** 모든 세션을 끝내고 본인 확인 표시를 지운다 */
    private fun endLogin(memberId: UUID, reason: String) {
        loginSessionService.endAllAfterCommit(memberId, reason)
        cleanUpAfterCommit("본인 확인 표시 지우기", memberId) { memberVerificationStore.clear(memberId) }
    }

    private fun record(
        member: MemberPrincipal,
        action: String,
        detail: String? = null,
    ) = auditLogService.success(
        actorId = member.id,
        actorType = AuditActorType.of(member.memberType),
        action = action,
        targetType = AuditTargetType.MEMBER,
        targetId = member.id.toString(),
        detail = detail,
    )
}
