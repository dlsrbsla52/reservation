package com.media.bus.iam.admin.service

import com.media.bus.common.exceptions.BusinessException
import com.media.bus.common.exceptions.ServiceException
import com.media.bus.common.web.wrapper.PageResult
import com.media.bus.contract.entity.member.MemberType
import com.media.bus.iam.admin.dto.*
import com.media.bus.iam.admin.entity.MemberStatusHistoryEntity
import com.media.bus.iam.admin.guard.AdminRegisterRequestValidator
import com.media.bus.iam.admin.repository.MemberStatusHistoryRepository
import com.media.bus.iam.auth.entity.MemberRoleEntity
import com.media.bus.iam.auth.guard.ActiveMasterGuard
import com.media.bus.iam.auth.repository.MemberRoleRepository
import com.media.bus.iam.auth.repository.RolePermissionRepository
import com.media.bus.iam.auth.repository.RoleRepository
import com.media.bus.iam.auth.result.AuthResult
import com.media.bus.iam.auth.service.RoleResolutionService
import com.media.bus.iam.auth.session.LoginSessionService
import com.media.bus.iam.member.entity.MemberEntity
import com.media.bus.iam.member.entity.enumerated.MemberStatus
import com.media.bus.iam.member.repository.MemberRepository
import com.media.bus.iam.support.flushNewMember
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.util.*

/** 어드민 멤버 생성 비즈니스 로직 서비스 */
@Service
class AdminMemberService(
    private val roleRepository: RoleRepository,
    private val commissionService: AdminCommissionService,
    private val adminRegisterRequestValidator: AdminRegisterRequestValidator,
    private val memberRepository: MemberRepository,
    private val roleResolutionService: RoleResolutionService,
    private val loginSessionService: LoginSessionService,
    private val memberRoleRepository: MemberRoleRepository,
    private val rolePermissionRepository: RolePermissionRepository,
    private val memberStatusHistoryRepository: MemberStatusHistoryRepository,
    private val activeMasterGuard: ActiveMasterGuard,
) {

    private val log = LoggerFactory.getLogger(javaClass)

    /** 어드민 멤버를 생성한다. */
    @Transactional
    fun createAdminMember(request: CreateAdminMemberRequest, encodedPassword: String): AdminMemberResponse {
        adminRegisterRequestValidator.validate(request)

        val member = MemberEntity.createAdmin(
            loginId = request.loginId,
            encodedPassword = encodedPassword,
            email = request.email,
            phoneNumber = request.phoneNumber,
            memberName = request.memberName,
        )
        flushNewMember()

        val role = roleRepository.findByName(request.memberType.name)
            ?: throw ServiceException(AuthResult.ROLE_NOT_FOUND)
        MemberRoleEntity.create(member, role)
        commissionService.initManagerCommission(member.id.value)

        log.info(
            "[AdminMemberService.createAdminMember] 어드민 멤버 생성 완료. memberId={}, memberType={}",
            member.id.value,
            request.memberType,
        )

        return AdminMemberResponse.of(member, request.memberType)
    }

    /** 전체 회원 목록을 페이지네이션으로 조회한다. */
    @Transactional(readOnly = true)
    fun findAllMembers(page: Int, size: Int): PageResult<AdminMemberListResponse> {
        val members = memberRepository.findAllPaged(page, size)
        val totalCnt = memberRepository.count()

        val memberTypeMap = roleResolutionService.resolveTypesForMembers(members.map { it.id.value })
        val items = members.map { member ->
            val memberType = memberTypeMap[member.id.value]
                ?: throw ServiceException(AuthResult.ROLE_NOT_FOUND)
            AdminMemberListResponse.of(member, memberType)
        }

        return PageResult(
            items = items,
            totalCnt = totalCnt,
            pageRows = size,
            pageNum = page,
        )
    }

    /** 회원 상세 정보를 조회한다 (역할 및 권한 포함). */
    @Transactional(readOnly = true)
    fun findMemberDetail(memberId: UUID): AdminMemberDetailResponse {
        val member = memberRepository.findById(memberId)
            ?: throw BusinessException(AuthResult.MEMBER_NOT_FOUND)

        val memberRole = memberRoleRepository.findByMemberId(memberId)
            ?: throw ServiceException(AuthResult.MEMBER_ROLE_NOT_FOUND)

        val role = memberRole.role
        val memberType = MemberType.valueOf(role.name)
        val permissions = rolePermissionRepository.findByRoleId(role.id.value)
            .map { it.permission }

        return AdminMemberDetailResponse.of(member, memberType, role, permissions)
    }

    /** 회원을 모든 기기에서 로그아웃시킨다. 비밀번호가 샜으면 다시 로그인할 수 있으므로 정지와 함께 쓴다. */
    @Transactional(readOnly = true)
    fun forceLogout(targetMemberId: UUID) {
        memberRepository.findById(targetMemberId) ?: throw BusinessException(AuthResult.MEMBER_NOT_FOUND)

        loginSessionService.endAll(targetMemberId)

        log.info("[AdminMemberService.forceLogout] 강제 로그아웃 완료. targetMemberId={}", targetMemberId)
    }

    /** 임시 비밀번호로 바꾸고 다음 로그인 때 변경을 강제한다. 정지 상태는 그대로 둔다 */
    @Transactional
    fun resetPassword(
        requesterId: UUID,
        targetMemberId: UUID,
        encodedPassword: String,
    ) {
        if (requesterId == targetMemberId) throw BusinessException(AuthResult.CANNOT_RESET_OWN_PASSWORD)

        val member = memberRepository.findById(targetMemberId) ?: throw BusinessException(AuthResult.MEMBER_NOT_FOUND)

        if (member.status == MemberStatus.WITHDRAWN) throw BusinessException(AuthResult.MEMBER_NOT_ACTIVE)

        member.reissuePassword(encodedPassword)

        log.info("[AdminMemberService.resetPassword] 비밀번호 초기화 완료. targetMemberId={}", targetMemberId)
    }

    /** 회원 계정을 정지한다. 최고 관리자도 다른 최고 관리자가 정지할 수 있다. */
    @Transactional
    fun suspendMember(
        requesterId: UUID,
        targetMemberId: UUID,
        reason: String,
    ) {
        if (requesterId == targetMemberId) {
            throw BusinessException(AuthResult.CANNOT_SUSPEND_SELF)
        }

        val member = memberRepository.findById(targetMemberId)
            ?: throw BusinessException(AuthResult.MEMBER_NOT_FOUND)

        if (member.status != MemberStatus.ACTIVE && member.status != MemberStatus.INACTIVE) {
            throw BusinessException(AuthResult.MEMBER_NOT_ACTIVE)
        }

        val requester = memberRepository.findById(requesterId)
            ?: throw BusinessException(AuthResult.MEMBER_NOT_FOUND)

        activeMasterGuard.requireAnotherActiveMaster(targetMemberId)

        val previousStatus = member.status
        member.suspend()

        MemberStatusHistoryEntity.create(
            member = member,
            previousStatus = previousStatus,
            newStatus = MemberStatus.SUSPENDED,
            reason = reason,
            changedBy = requester,
        )

        loginSessionService.endAll(targetMemberId)

        log.info("[AdminMemberService.suspendMember] 회원 정지 완료. targetMemberId={}", targetMemberId)
    }

    /** 정지된 회원의 계정을 해제한다. */
    @Transactional
    fun unsuspendMember(
        requesterId: UUID,
        targetMemberId: UUID,
        reason: String,
    ) {
        val member = memberRepository.findById(targetMemberId)
            ?: throw BusinessException(AuthResult.MEMBER_NOT_FOUND)

        if (member.status != MemberStatus.SUSPENDED) {
            throw BusinessException(AuthResult.MEMBER_NOT_SUSPENDED)
        }

        val requester = memberRepository.findById(requesterId)
            ?: throw BusinessException(AuthResult.MEMBER_NOT_FOUND)

        val previousStatus = member.status
        member.unsuspend()

        MemberStatusHistoryEntity.create(
            member = member,
            previousStatus = previousStatus,
            newStatus = MemberStatus.ACTIVE,
            reason = reason,
            changedBy = requester,
        )

        log.info("[AdminMemberService.unsuspendMember] 회원 정지 해제 완료. targetMemberId={}", targetMemberId)
    }

    /** 특정 회원의 상태 변경 이력을 조회한다. */
    @Transactional(readOnly = true)
    fun findMemberStatusHistory(memberId: UUID): List<MemberStatusHistoryResponse> {
        memberRepository.findById(memberId)
            ?: throw BusinessException(AuthResult.MEMBER_NOT_FOUND)

        return memberStatusHistoryRepository.findByMemberId(memberId)
            .map { MemberStatusHistoryResponse.of(it) }
    }

    /** 키워드로 회원을 검색한다 (loginId, email, memberName 전방 일치 검색). */
    @Transactional(readOnly = true)
    fun searchMembers(keyword: String): List<AdminMemberListResponse> =
        memberRepository.searchByKeyword(keyword).map {
            val memberType = MemberType.valueOf(it.roleName)
            AdminMemberListResponse.of(it.member, memberType)
        }
}
