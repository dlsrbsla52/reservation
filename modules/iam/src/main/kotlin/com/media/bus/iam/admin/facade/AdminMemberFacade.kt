package com.media.bus.iam.admin.facade

import com.media.bus.common.web.wrapper.PageResult
import com.media.bus.iam.admin.dto.*
import com.media.bus.iam.admin.service.AdminCommissionService
import com.media.bus.iam.admin.service.AdminMemberService
import com.media.bus.iam.audit.AuditAction
import com.media.bus.iam.audit.AuditTargetType
import com.media.bus.iam.audit.service.AuditLogService
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.util.*

/** 어드민 멤버 관리 Facade */
@Service
class AdminMemberFacade(
    private val adminMemberService: AdminMemberService,
    private val commissionService: AdminCommissionService,
    private val auditLogService: AuditLogService,
) {

    /** 어드민 멤버를 생성하고 기본 커미션(10%)을 초기화한다. */
    @Transactional
    fun createAdminMember(requesterId: UUID, request: CreateAdminMemberRequest): AdminMemberResponse {
        val response = adminMemberService.createAdminMember(requesterId, request)
        commissionService.initManagerCommission(response.memberId)
        return response
    }

    fun findAllMembers(requesterId: UUID, page: Int, size: Int): PageResult<AdminMemberListResponse> =
        adminMemberService.findAllMembers(page.coerceAtLeast(0), size.coerceIn(1, MAX_PAGE_SIZE)).also { recordSearch(requesterId, emptyList(), it.items.size) }

    fun findMemberDetail(requesterId: UUID, memberId: UUID): AdminMemberDetailResponse =
        adminMemberService.findMemberDetail(memberId).also {
            auditLogService.adminAction(requesterId, AuditAction.MEMBER_VIEW, AuditTargetType.MEMBER, memberId)
        }

    fun suspendMember(requesterId: UUID, targetMemberId: UUID, reason: String) =
        adminMemberService.suspendMember(requesterId, targetMemberId, reason)

    fun unsuspendMember(requesterId: UUID, targetMemberId: UUID, reason: String) =
        adminMemberService.unsuspendMember(requesterId, targetMemberId, reason)

    fun forceLogout(requesterId: UUID, targetMemberId: UUID) =
        adminMemberService.forceLogout(requesterId, targetMemberId)

    fun findMemberStatusHistory(memberId: UUID): List<MemberStatusHistoryResponse> =
        adminMemberService.findMemberStatusHistory(memberId)

    fun searchMembers(requesterId: UUID, keyword: String): List<AdminMemberListResponse> =
        adminMemberService.searchMembers(keyword).also { recordSearch(requesterId, listOf("keyword"), it.size) }

    /** 검색어는 개인정보이므로 조건의 이름만 남긴다. */
    private fun recordSearch(requesterId: UUID, conditions: List<String>, count: Int) = auditLogService.adminAction(
        requesterId, AuditAction.MEMBER_SEARCH, AuditTargetType.MEMBER, null, "conditions" to conditions, "count" to count,
    )

    private companion object {
        const val MAX_PAGE_SIZE = 100
    }
}
