package com.media.bus.iam.admin.facade

import com.media.bus.iam.admin.dto.AssignPermissionRequest
import com.media.bus.iam.admin.dto.ChangeMemberRoleRequest
import com.media.bus.iam.admin.service.AdminAuthorizationService
import com.media.bus.iam.audit.AuditAction
import com.media.bus.iam.audit.AuditTargetType
import com.media.bus.iam.audit.service.AuditLogService
import com.media.bus.iam.auth.session.LoginSessionService
import org.springframework.stereotype.Service
import java.util.*

/** 역할·권한 변경 Facade. 감사 로그는 서비스의 트랜잭션이 끝나 DB 연결을 돌려준 뒤에 기록한다. */
@Service
class AdminAuthorizationFacade(
    private val adminAuthorizationService: AdminAuthorizationService,
    private val loginSessionService: LoginSessionService,
    private val auditLogService: AuditLogService,
) {

    fun assignPermissionToRole(
        requesterId: UUID,
        roleId: UUID,
        request: AssignPermissionRequest,
    ) {
        val roleName = adminAuthorizationService.assignPermissionToRole(requesterId, roleId, request)
        auditLogService.adminAction(
            requesterId,
            AuditAction.ROLE_PERMISSION_ASSIGN,
            AuditTargetType.ROLE,
            roleId,
            "roleName" to roleName,
            "permissionName" to request.permissionName,
        )
    }

    fun revokePermissionFromRole(
        requesterId: UUID,
        roleId: UUID,
        permissionName: String,
    ) {
        val roleName = adminAuthorizationService.revokePermissionFromRole(requesterId, roleId, permissionName)
        auditLogService.adminAction(
            requesterId,
            AuditAction.ROLE_PERMISSION_REVOKE,
            AuditTargetType.ROLE,
            roleId,
            "roleName" to roleName,
            "permissionName" to permissionName,
        )
    }

    /** 회원의 역할을 바꾸고 감사 기록을 남긴 뒤 모든 세션을 끝낸다 */
    fun changeMemberRole(
        requesterId: UUID,
        memberId: UUID,
        request: ChangeMemberRoleRequest,
    ) {
        val previousRoleName = adminAuthorizationService.changeMemberRole(requesterId, memberId, request)
        auditLogService.adminAction(
            requesterId,
            AuditAction.ROLE_CHANGE,
            AuditTargetType.MEMBER,
            memberId,
            "before" to previousRoleName,
            "after" to request.roleName,
        )
        loginSessionService.endAllAfterCommit(memberId, "역할 변경")
    }
}
