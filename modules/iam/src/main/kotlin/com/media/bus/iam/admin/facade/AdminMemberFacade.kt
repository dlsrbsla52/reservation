package com.media.bus.iam.admin.facade

import com.media.bus.common.web.wrapper.PageResult
import com.media.bus.iam.admin.dto.*
import com.media.bus.iam.admin.service.AdminMemberService
import com.media.bus.iam.audit.AuditAction
import com.media.bus.iam.audit.AuditTargetType
import com.media.bus.iam.audit.service.AuditLogService
import com.media.bus.iam.auth.service.PasswordVerifier
import com.media.bus.iam.auth.session.LoginSessionService
import org.slf4j.LoggerFactory
import org.springframework.dao.DataAccessException
import org.springframework.stereotype.Service
import java.util.*

/** 어드민 멤버 관리 Facade. 감사 로그는 서비스의 트랜잭션이 끝나 DB 연결을 돌려준 뒤에 기록한다. */
@Service
class AdminMemberFacade(
    private val adminMemberService: AdminMemberService,
    private val passwordVerifier: PasswordVerifier,
    private val loginSessionService: LoginSessionService,
    private val auditLogService: AuditLogService,
) {

    private val log = LoggerFactory.getLogger(javaClass)

    /** 어드민 멤버를 생성하고 기본 커미션(10%)을 초기화한다. */
    fun createAdminMember(requesterId: UUID, request: CreateAdminMemberRequest): AdminMemberResponse {
        val encodedPassword = passwordVerifier.encode(request.password)

        return adminMemberService.createAdminMember(request, encodedPassword).also {
            auditLogService.adminAction(
                requesterId,
                AuditAction.ADMIN_CREATE,
                AuditTargetType.MEMBER,
                it.memberId,
                "memberType" to request.memberType.name,
            )
        }
    }

    fun findAllMembers(
        requesterId: UUID,
        page: Int,
        size: Int,
    ): PageResult<AdminMemberListResponse> =
        adminMemberService.findAllMembers(page.coerceAtLeast(0), size.coerceIn(1, MAX_PAGE_SIZE)).also {
            recordSearch(requesterId, emptyList(), it.items.size)
        }

    fun findMemberDetail(requesterId: UUID, memberId: UUID): AdminMemberDetailResponse =
        adminMemberService.findMemberDetail(memberId).also {
            auditLogService.adminAction(requesterId, AuditAction.MEMBER_VIEW, AuditTargetType.MEMBER, memberId)
        }

    fun suspendMember(
        requesterId: UUID,
        targetMemberId: UUID,
        reason: String,
    ) {
        adminMemberService.suspendMember(requesterId, targetMemberId, reason)
        auditLogService.adminAction(requesterId, AuditAction.MEMBER_SUSPEND, AuditTargetType.MEMBER, targetMemberId, "reason" to reason)
    }

    fun unsuspendMember(
        requesterId: UUID,
        targetMemberId: UUID,
        reason: String,
    ) {
        adminMemberService.unsuspendMember(requesterId, targetMemberId, reason)
        auditLogService.adminAction(requesterId, AuditAction.MEMBER_UNSUSPEND, AuditTargetType.MEMBER, targetMemberId, "reason" to reason)
    }

    fun forceLogout(requesterId: UUID, targetMemberId: UUID) {
        adminMemberService.forceLogout(targetMemberId)
        auditLogService.adminAction(requesterId, AuditAction.MEMBER_FORCE_LOGOUT, AuditTargetType.MEMBER, targetMemberId)
    }

    /** 임시 비밀번호로 바꾸고 감사 기록을 남긴 뒤 모든 세션을 끝낸다 */
    fun resetPassword(
        requesterId: UUID,
        targetMemberId: UUID,
        password: String,
    ) {
        adminMemberService.resetPassword(requesterId, targetMemberId, passwordVerifier.encode(password))
        auditLogService.adminAction(requesterId, AuditAction.MEMBER_PASSWORD_RESET, AuditTargetType.MEMBER, targetMemberId)
        endSessions(targetMemberId)
    }

    fun findMemberStatusHistory(memberId: UUID): List<MemberStatusHistoryResponse> =
        adminMemberService.findMemberStatusHistory(memberId)

    fun searchMembers(requesterId: UUID, keyword: String): List<AdminMemberListResponse> =
        adminMemberService.searchMembers(keyword).also { recordSearch(requesterId, listOf("keyword"), it.size) }

    /** 세션 저장소 장애로 끝내지 못하면 ERROR만 남긴다. 남은 세션은 로그인 재확인에서 끊긴다 */
    private fun endSessions(memberId: UUID) {
        try {
            loginSessionService.endAll(memberId)
        } catch (e: DataAccessException) {
            log.error("[AdminMemberFacade] 비밀번호 초기화 뒤 세션 끝내기 실패. memberId={}", memberId, e)
        }
    }

    /** 검색어는 개인정보이므로 조건의 이름만 남긴다. */
    private fun recordSearch(
        requesterId: UUID,
        conditions: List<String>,
        count: Int,
    ) = auditLogService.adminAction(
        requesterId,
        AuditAction.MEMBER_SEARCH,
        AuditTargetType.MEMBER,
        null,
        "conditions" to conditions,
        "count" to count,
    )

    private companion object {

        const val MAX_PAGE_SIZE = 100
    }
}
