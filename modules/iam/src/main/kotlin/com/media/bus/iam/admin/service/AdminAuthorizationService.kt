package com.media.bus.iam.admin.service

import com.media.bus.common.exceptions.BusinessException
import com.media.bus.common.persistence.SQLSTATE_UNIQUE_VIOLATION
import com.media.bus.common.persistence.flushTranslating
import com.media.bus.contract.entity.member.MemberType
import com.media.bus.contract.entity.member.Permission
import com.media.bus.iam.admin.dto.*
import com.media.bus.iam.auth.entity.MemberRoleEntity
import com.media.bus.iam.auth.entity.RolePermissionEntity
import com.media.bus.iam.auth.guard.ActiveMasterGuard
import com.media.bus.iam.auth.repository.MemberRoleRepository
import com.media.bus.iam.auth.repository.PermissionRepository
import com.media.bus.iam.auth.repository.RolePermissionRepository
import com.media.bus.iam.auth.repository.RoleRepository
import com.media.bus.iam.auth.result.AuthResult
import com.media.bus.iam.member.repository.MemberRepository
import com.media.bus.iam.support.lockActiveRequester
import com.media.bus.iam.support.lockWithActiveRequester
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.util.*

/** 어드민 권한 관리 비즈니스 로직 서비스 */
@Service
class AdminAuthorizationService(
    private val roleRepository: RoleRepository,
    private val permissionRepository: PermissionRepository,
    private val rolePermissionRepository: RolePermissionRepository,
    private val memberRoleRepository: MemberRoleRepository,
    private val memberRepository: MemberRepository,
    private val commissionService: AdminCommissionService,
    private val activeMasterGuard: ActiveMasterGuard,
) {

    private val log = LoggerFactory.getLogger(javaClass)

    /** 전체 역할 목록을 조회한다. */
    @Transactional(readOnly = true)
    fun findAllRoles(): List<RoleResponse> =
        roleRepository.findAll().map { RoleResponse.of(it) }

    /** 역할 상세 정보를 조회한다 (연결된 권한 포함). */
    @Transactional(readOnly = true)
    fun findRoleDetail(roleId: UUID): RoleDetailResponse {
        val role = roleRepository.findById(roleId)
            ?: throw BusinessException(AuthResult.ROLE_NOT_FOUND)

        val permissions = rolePermissionRepository.findPermissionsByRoleId(roleId)

        return RoleDetailResponse.of(role, permissions)
    }

    /** 전체 권한 목록을 조회한다. */
    @Transactional(readOnly = true)
    fun findAllPermissions(): List<PermissionResponse> =
        permissionRepository.findAll().map { PermissionResponse.of(it) }

    /** 역할에 할당된 권한 목록을 조회한다. */
    @Transactional(readOnly = true)
    fun findPermissionsByRoleId(roleId: UUID): List<PermissionResponse> {
        roleRepository.findById(roleId)
            ?: throw BusinessException(AuthResult.ROLE_NOT_FOUND)

        return rolePermissionRepository.findPermissionsByRoleId(roleId)
            .map { PermissionResponse.of(it) }
    }

    /** 역할에 권한을 할당하고 그 역할의 이름을 돌려준다. 요청자의 행을 먼저 잠가 정지된 관리자는 할당하지 못한다. */
    @Transactional
    fun assignPermissionToRole(
        requesterId: UUID,
        roleId: UUID,
        request: AssignPermissionRequest,
    ): String {
        memberRepository.lockActiveRequester(requesterId)
        val role = roleRepository.findById(roleId)
            ?: throw BusinessException(AuthResult.ROLE_NOT_FOUND)

        val permission = permissionRepository.findByName(request.permissionName)
            ?: throw BusinessException(AuthResult.PERMISSION_NOT_FOUND)

        rolePermissionRepository.findByRoleIdAndPermissionName(roleId, request.permissionName)
            ?.let { throw BusinessException(AuthResult.ROLE_PERMISSION_ALREADY_EXISTS) }

        RolePermissionEntity.create(role, permission)
        flushMapping()

        log.info(
            "[AdminAuthorizationService.assignPermissionToRole] 역할에 권한 할당 완료. roleId={}, permissionName={}",
            roleId,
            request.permissionName,
        )

        return role.name
    }

    /** 역할에서 권한을 해제하고 그 역할의 이름을 돌려준다. 요청자의 행을 먼저 잠가 정지된 관리자는 해제하지 못한다. */
    @Transactional
    fun revokePermissionFromRole(
        requesterId: UUID,
        roleId: UUID,
        permissionName: String,
    ): String {
        memberRepository.lockActiveRequester(requesterId)
        val role = roleRepository.findById(roleId)
            ?: throw BusinessException(AuthResult.ROLE_NOT_FOUND)

        if (role.name == MemberType.ADMIN_MASTER.name && permissionName == Permission.MANAGE.name) {
            throw BusinessException(AuthResult.MASTER_MANAGE_REQUIRED)
        }

        val rolePermission = rolePermissionRepository.findByRoleIdAndPermissionName(roleId, permissionName)
            ?: throw BusinessException(AuthResult.ROLE_PERMISSION_NOT_FOUND)

        rolePermission.delete()

        log.info(
            "[AdminAuthorizationService.revokePermissionFromRole] 역할에서 권한 해제 완료. roleId={}, permissionName={}",
            roleId,
            permissionName,
        )

        return role.name
    }

    /** 회원의 역할 및 권한 정보를 조회한다. */
    @Transactional(readOnly = true)
    fun findMemberRole(memberId: UUID): MemberRoleResponse {
        val memberRole = memberRoleRepository.findByMemberId(memberId)
            ?: throw BusinessException(AuthResult.MEMBER_ROLE_NOT_FOUND)

        val role = memberRole.role
        val permissions = rolePermissionRepository.findPermissionsByRoleId(role.id.value)

        return MemberRoleResponse.of(memberId, role, permissions)
    }

    /** 회원의 역할을 바꾸고 바꾸기 전 역할의 이름을 돌려준다. 기존 역할이 없으면 새로 할당하고, 관리자 유형으로 바꾸면 기본 정산 비율도 만든다. */
    @Transactional
    fun changeMemberRole(
        requesterId: UUID,
        memberId: UUID,
        request: ChangeMemberRoleRequest,
    ): String? {
        if (requesterId == memberId) throw BusinessException(AuthResult.CANNOT_CHANGE_OWN_ROLE)

        val member = memberRepository.lockWithActiveRequester(requesterId, memberId).target

        val newRole = roleRepository.findByName(request.roleName)
            ?: throw BusinessException(AuthResult.ROLE_NOT_FOUND)

        val existingMemberRole = memberRoleRepository.findByMemberId(memberId)
        val previousRoleName = existingMemberRole?.role?.name

        if (newRole.name == PARTNER_ROLE || previousRoleName == PARTNER_ROLE) {
            throw BusinessException(AuthResult.PARTNER_ROLE_NOT_ASSIGNABLE)
        }

        if (newRole.name != MemberType.ADMIN_MASTER.name) {
            activeMasterGuard.requireAnotherActiveMaster(memberId)
        }

        if (existingMemberRole != null) {
            existingMemberRole.role = newRole
        } else {
            MemberRoleEntity.create(member, newRole)
        }

        if (MemberType.fromName(newRole.name)?.isAdmin == true) {
            commissionService.ensureManagerCommission(memberId, requesterId)
        }

        log.info(
            "[AdminAuthorizationService.changeMemberRole] 회원 역할 변경 완료. memberId={}, roleName={}",
            memberId,
            request.roleName,
        )

        return previousRoleName
    }

    /** 중복 검사와 저장 사이에 다른 요청이 같은 권한을 먼저 할당했으면 중복으로 알린다 */
    private fun flushMapping() =
        flushTranslating(SQLSTATE_UNIQUE_VIOLATION) { BusinessException(AuthResult.ROLE_PERMISSION_ALREADY_EXISTS) }

    private companion object {

        const val PARTNER_ROLE = "PARTNER"
    }
}
