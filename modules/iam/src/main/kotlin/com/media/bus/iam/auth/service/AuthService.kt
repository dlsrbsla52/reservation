package com.media.bus.iam.auth.service

import com.media.bus.common.exceptions.BaseException
import com.media.bus.common.exceptions.BusinessException
import com.media.bus.common.exceptions.NoAuthenticationException
import com.media.bus.common.exceptions.NoAuthorizationException
import com.media.bus.common.result.type.CommonResult
import com.media.bus.contract.entity.member.MemberType
import com.media.bus.contract.security.LoginSite
import com.media.bus.contract.security.MemberPrincipal
import com.media.bus.iam.admin.entity.MemberStatusHistoryEntity
import com.media.bus.iam.audit.AuditAction
import com.media.bus.iam.audit.AuditTargetType
import com.media.bus.iam.audit.entity.enumerated.AuditActorType
import com.media.bus.iam.audit.service.AuditLogService
import com.media.bus.iam.auth.dto.*
import com.media.bus.iam.auth.entity.MemberRoleEntity
import com.media.bus.iam.auth.guard.PasswordResetValidator
import com.media.bus.iam.auth.guard.RegisterRequestValidator
import com.media.bus.iam.auth.repository.RoleRepository
import com.media.bus.iam.auth.result.AuthResult
import com.media.bus.iam.auth.session.LoginSessionService
import com.media.bus.iam.member.entity.MemberEntity
import com.media.bus.iam.member.entity.enumerated.MemberStatus
import com.media.bus.iam.member.repository.MemberRepository
import org.slf4j.LoggerFactory
import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.security.crypto.password.PasswordEncoder
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Duration
import java.util.*

/** 회원 인증/인가 비즈니스 로직 서비스 */
@Service
class AuthService(
    private val memberRepository: MemberRepository,
    private val passwordEncoder: PasswordEncoder,
    private val redisTemplate: StringRedisTemplate,
    private val roleRepository: RoleRepository,
    private val registerRequestValidator: RegisterRequestValidator,
    private val passwordResetValidator: PasswordResetValidator,
    private val roleResolutionService: RoleResolutionService,
    private val memberPrincipalService: MemberPrincipalService,
    private val loginSessionService: LoginSessionService,
    private val auditLogService: AuditLogService,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    companion object {
        private const val EMAIL_VERIFY_KEY_PREFIX = "email-verify:"
        private val EMAIL_VERIFY_TTL = Duration.ofHours(24)

        private const val MEMBER_VERIFY_KEY_PREFIX = "member-verify:"
        private val MEMBER_VERIFY_TTL = Duration.ofMinutes(5)

        private const val PASSWORD_RESET_KEY_PREFIX = "password-reset:"
        private val PASSWORD_RESET_TTL = Duration.ofHours(1)
    }

    /** 회원가입 처리. */
    @Transactional
    fun register(request: RegisterRequest) {
        registerRequestValidator.validate(request)

        val member = MemberEntity.create(
            loginId = request.loginId,
            encodedPassword = passwordEncoder.encode(request.password)!!,
            email = request.email,
            phoneNumber = request.phoneNumber,
            businessNumber = request.businessNumber,
            memberName = request.memberName,
        )

        val role = roleRepository.findByName(request.memberType.name)
            ?: throw BaseException(AuthResult.ROLE_NOT_FOUND)
        MemberRoleEntity.create(member, role)

        val verifyToken = UUID.randomUUID().toString()
        redisTemplate.opsForValue().set(
            EMAIL_VERIFY_KEY_PREFIX + verifyToken,
            member.id.value.toString(),
            EMAIL_VERIFY_TTL,
        )

        log.info("[AuthService.register] 회원가입 완료. memberId={}, email={}", member.id.value, member.email)
        log.debug("[개발용] 이메일 인증 토큰: {}", verifyToken)
    }

    /** 아이디와 비밀번호를 확인하고 로그인할 회원의 인증 정보를 돌려준다. */
    @Transactional(readOnly = true)
    fun login(request: LoginRequest, site: LoginSite): MemberPrincipal {
        val member = memberRepository.findByLoginId(request.loginId)
            ?: throw NoAuthenticationException(CommonResult.BAD_CREDENTIAL_FAIL)

        if (!passwordEncoder.matches(request.password, member.password)) {
            throw NoAuthenticationException(CommonResult.BAD_CREDENTIAL_FAIL)
        }

        blockedReason(member.status)?.let { throw NoAuthenticationException(it) }

        val memberType = roleResolutionService.resolveMemberType(member.id.value)
        validateLoginSite(memberType, site)

        return memberPrincipalService.create(member, memberType, site)
    }

    /** 이메일 인증 처리. */
    @Transactional
    fun verifyEmail(token: String) {
        val memberId = redisTemplate.opsForValue().get(EMAIL_VERIFY_KEY_PREFIX + token)
            ?: throw NoAuthenticationException(CommonResult.EMAIL_TOKEN_INVALID_FAIL)

        val member = memberRepository.findById(UUID.fromString(memberId))
            ?: throw NoAuthenticationException(CommonResult.USER_NOT_FOUND_FAIL)

        member.verifyEmail()
        redisTemplate.delete(EMAIL_VERIFY_KEY_PREFIX + token)

        log.info("[AuthService.verifyEmail] 이메일 인증 완료. memberId={}", memberId)
    }

    /** 2차 본인 인증. */
    @Transactional(readOnly = true)
    fun verifyMember(memberId: String, request: VerifyMemberRequest) {
        val member = memberRepository.findById(UUID.fromString(memberId))
            ?: throw NoAuthenticationException(CommonResult.USER_NOT_FOUND_FAIL)

        if (!passwordEncoder.matches(request.password, member.password)) {
            throw NoAuthenticationException(CommonResult.AUTHENTICATION_FAIL)
        }

        redisTemplate.opsForValue().set(
            MEMBER_VERIFY_KEY_PREFIX + memberId,
            "verified",
            MEMBER_VERIFY_TTL,
        )

        log.info("[AuthService.verifyMember] 2차 본인 인증 성공. memberId={}", memberId)
    }

    /** 2차 본인 인증 완료 여부를 확인한다. */
    fun checkVerified(memberId: String) {
        val verified = redisTemplate.opsForValue().get(MEMBER_VERIFY_KEY_PREFIX + memberId)
        if (verified == null) {
            throw NoAuthenticationException(AuthResult.VERIFY_REQUIRED)
        }
    }

    /** 2차 본인 인증 상태를 Redis에서 삭제한다. */
    fun clearVerification(memberId: String) {
        redisTemplate.delete(MEMBER_VERIFY_KEY_PREFIX + memberId)
    }

    /** 비밀번호 초기화 요청. */
    @Transactional(readOnly = true)
    fun requestPasswordReset(request: PasswordResetRequest) {
        passwordResetValidator.validate(request)

        val member = request.loginId?.let { memberRepository.findByLoginId(it) }
            ?: request.email?.let { memberRepository.findByEmail(it) }

        if (member == null || member.status != MemberStatus.ACTIVE) {
            log.debug("[AuthService.requestPasswordReset] 회원 조회 실패 또는 비활성 상태. 조용히 반환.")
            return
        }

        val resetToken = UUID.randomUUID().toString()
        redisTemplate.opsForValue().set(
            PASSWORD_RESET_KEY_PREFIX + resetToken,
            member.id.value.toString(),
            PASSWORD_RESET_TTL,
        )

        log.info("[AuthService.requestPasswordReset] 비밀번호 초기화 토큰 발급. memberId={}", member.id.value)
        log.debug("[개발용] 비밀번호 초기화 토큰: {}", resetToken)
    }

    /** 비밀번호 초기화 토큰 유효성 확인. */
    fun verifyPasswordResetToken(token: String) {
        redisTemplate.opsForValue().get(PASSWORD_RESET_KEY_PREFIX + token)
            ?: throw BusinessException(AuthResult.PASSWORD_RESET_TOKEN_INVALID)
    }

    /** 로그인 상태에서 사용자가 직접 비밀번호를 변경한다. */
    @Transactional
    fun changePassword(memberId: String, request: PasswordChangeRequest) {
        val member = memberRepository.findById(UUID.fromString(memberId))
            ?: throw BaseException(AuthResult.MEMBER_NOT_FOUND)

        if (!passwordEncoder.matches(request.currentPassword, member.password)) {
            auditLogService.failure(
                actorId = member.id.value,
                actorType = AuditActorType.MEMBER,
                action = AuditAction.PASSWORD_CHANGE,
                targetType = AuditTargetType.MEMBER,
                targetId = memberId,
                detail = """{"reason":"CURRENT_PASSWORD_MISMATCH"}""",
            )
            throw NoAuthenticationException(AuthResult.CURRENT_PASSWORD_MISMATCH)
        }

        if (passwordEncoder.matches(request.newPassword, member.password)) {
            auditLogService.failure(
                actorId = member.id.value,
                actorType = AuditActorType.MEMBER,
                action = AuditAction.PASSWORD_CHANGE,
                targetType = AuditTargetType.MEMBER,
                targetId = memberId,
                detail = """{"reason":"SAME_AS_CURRENT"}""",
            )
            throw BusinessException(AuthResult.NEW_PASSWORD_SAME_AS_CURRENT)
        }

        member.changePassword(passwordEncoder.encode(request.newPassword)!!)

        loginSessionService.endAll(member.id.value)

        log.info("[AuthService.changePassword] 비밀번호 변경 완료. memberId={}", memberId)
        auditLogService.success(
            actorId = member.id.value,
            actorType = AuditActorType.MEMBER,
            action = AuditAction.PASSWORD_CHANGE,
            targetType = AuditTargetType.MEMBER,
            targetId = memberId,
        )
    }

    /** 비밀번호 초기화 확정. */
    @Transactional
    fun confirmPasswordReset(request: PasswordResetConfirmRequest) {
        val memberId = redisTemplate.opsForValue().get(PASSWORD_RESET_KEY_PREFIX + request.token)
            ?: throw BusinessException(AuthResult.PASSWORD_RESET_TOKEN_INVALID)

        val member = memberRepository.findById(UUID.fromString(memberId))
            ?: throw BaseException(AuthResult.MEMBER_NOT_FOUND)

        member.changePassword(passwordEncoder.encode(request.newPassword)!!)

        redisTemplate.delete(PASSWORD_RESET_KEY_PREFIX + request.token)
        loginSessionService.endAll(member.id.value)

        log.info("[AuthService.confirmPasswordReset] 비밀번호 초기화 완료. memberId={}", memberId)
        auditLogService.success(
            actorId = member.id.value,
            actorType = AuditActorType.ANONYMOUS,
            action = AuditAction.PASSWORD_RESET_CONFIRM,
            targetType = AuditTargetType.MEMBER,
            targetId = memberId,
        )
    }

    /** 사용자가 스스로 비활성화(INACTIVE)한 계정을 다시 활성화한다. */
    @Transactional
    fun reactivate(request: LoginRequest, site: LoginSite): MemberPrincipal {
        val member = memberRepository.findByLoginId(request.loginId)
            ?: throw NoAuthenticationException(CommonResult.BAD_CREDENTIAL_FAIL)

        if (!passwordEncoder.matches(request.password, member.password)) {
            throw NoAuthenticationException(CommonResult.BAD_CREDENTIAL_FAIL)
        }

        if (member.status != MemberStatus.INACTIVE) {
            throw BusinessException(CommonResult.ACCOUNT_NOT_INACTIVE_FAIL)
        }

        val memberType = roleResolutionService.resolveMemberType(member.id.value)
        validateLoginSite(memberType, site)

        val previousStatus = member.status
        member.reactivate()

        MemberStatusHistoryEntity.create(
            member = member,
            previousStatus = previousStatus,
            newStatus = MemberStatus.ACTIVE,
            reason = "사용자 본인 재활성화",
            changedBy = member,
        )

        log.info("[AuthService.reactivate] 계정 재활성화 완료. memberId={}", member.id.value)
        auditLogService.success(
            actorId = member.id.value,
            actorType = if (memberType.isAdmin) AuditActorType.ADMIN else AuditActorType.MEMBER,
            action = AuditAction.MEMBER_REACTIVATE,
            targetType = AuditTargetType.MEMBER,
            targetId = member.id.value.toString(),
        )
        return memberPrincipalService.create(member, memberType, site)
    }

    /** 활성 상태가 아닌 회원을 막는 사유를 돌려준다. 활성 상태면 null이다. */
    private fun blockedReason(status: MemberStatus): CommonResult? = when (status) {
        MemberStatus.INACTIVE -> CommonResult.ACCOUNT_INACTIVE_FAIL
        MemberStatus.SUSPENDED -> CommonResult.ACCOUNT_SUSPENDED_FAIL
        MemberStatus.WITHDRAWN -> CommonResult.ACCOUNT_WITHDRAWN_FAIL
        MemberStatus.ACTIVE -> null
    }

    /** 계정 유형과 로그인한 사이트가 맞는지 확인한다. */
    private fun validateLoginSite(memberType: MemberType, site: LoginSite) {
        if (site.accepts(memberType)) return
        throw when (site) {
            LoginSite.USER -> NoAuthorizationException(AuthResult.ADMIN_SITE_LOGIN_REQUIRED)
            LoginSite.ADMIN -> NoAuthorizationException(AuthResult.ADMIN_ACCOUNT_REQUIRED)
        }
    }
}
