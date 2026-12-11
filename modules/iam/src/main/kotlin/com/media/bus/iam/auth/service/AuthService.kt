package com.media.bus.iam.auth.service

import com.media.bus.common.exceptions.BaseException
import com.media.bus.common.exceptions.BusinessException
import com.media.bus.common.exceptions.NoAuthenticationException
import com.media.bus.common.result.type.CommonResult
import com.media.bus.contract.security.LoginSite
import com.media.bus.contract.security.MemberPrincipal
import com.media.bus.iam.audit.AuditAction
import com.media.bus.iam.audit.AuditTargetType
import com.media.bus.iam.audit.entity.enumerated.AuditActorType
import com.media.bus.iam.audit.service.AuditLogService
import com.media.bus.iam.auth.dto.*
import com.media.bus.iam.auth.guard.PasswordResetValidator
import com.media.bus.iam.auth.result.AuthResult
import com.media.bus.iam.member.entity.enumerated.MemberStatus
import com.media.bus.iam.member.repository.MemberRepository
import org.slf4j.LoggerFactory
import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Duration
import java.util.*

/** 회원 인증/인가 비즈니스 로직 서비스 */
@Service
class AuthService(
    private val memberRepository: MemberRepository,
    private val authMemberStore: AuthMemberStore,
    private val passwordVerifier: PasswordVerifier,
    private val redisTemplate: StringRedisTemplate,
    private val passwordResetValidator: PasswordResetValidator,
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
    fun register(request: RegisterRequest) {
        authMemberStore.validateRegistration(request)
        val encodedPassword = passwordVerifier.encode(request.password)
        val memberId = authMemberStore.register(request, encodedPassword, ::saveEmailVerifyToken)

        log.info("[AuthService.register] 회원가입 완료. memberId={}", memberId)
    }

    private fun saveEmailVerifyToken(memberId: UUID) {
        val verifyToken = UUID.randomUUID().toString()
        redisTemplate.opsForValue().set(EMAIL_VERIFY_KEY_PREFIX + verifyToken, memberId.toString(), EMAIL_VERIFY_TTL)
    }

    /** 아이디와 비밀번호를 확인하고 로그인할 회원의 인증 정보를 돌려준다. */
    fun login(request: LoginRequest, site: LoginSite): MemberPrincipal =
        authMemberStore.createPrincipal(authenticate(request), site)

    private fun authenticate(request: LoginRequest): MemberCredential {
        val credential = authMemberStore.findCredential(request.loginId)
        val matched = passwordVerifier.matches(request.password, credential?.passwordHash)
        if (credential == null || !matched) throw NoAuthenticationException(CommonResult.BAD_CREDENTIAL_FAIL)
        return credential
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
    fun verifyMember(memberId: String, request: VerifyMemberRequest) {
        val credential = authMemberStore.findCredential(UUID.fromString(memberId))
            ?: throw NoAuthenticationException(CommonResult.USER_NOT_FOUND_FAIL)

        if (!passwordVerifier.matches(request.password, credential.passwordHash)) {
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
    }

    /** 비밀번호 초기화 토큰 유효성 확인. */
    fun verifyPasswordResetToken(token: String) {
        redisTemplate.opsForValue().get(PASSWORD_RESET_KEY_PREFIX + token)
            ?: throw BusinessException(AuthResult.PASSWORD_RESET_TOKEN_INVALID)
    }

    /** 로그인 상태에서 사용자가 직접 비밀번호를 변경한다. */
    fun changePassword(memberId: String, request: PasswordChangeRequest) {
        val credential = authMemberStore.findCredential(UUID.fromString(memberId))
            ?: throw BaseException(AuthResult.MEMBER_NOT_FOUND)

        if (!passwordVerifier.matches(request.currentPassword, credential.passwordHash)) {
            auditPasswordChangeFailure(credential.memberId, "CURRENT_PASSWORD_MISMATCH")
            throw NoAuthenticationException(AuthResult.CURRENT_PASSWORD_MISMATCH)
        }

        if (request.newPassword == request.currentPassword) {
            auditPasswordChangeFailure(credential.memberId, "SAME_AS_CURRENT")
            throw BusinessException(AuthResult.NEW_PASSWORD_SAME_AS_CURRENT)
        }

        authMemberStore.changePassword(credential, passwordVerifier.encode(request.newPassword))

        log.info("[AuthService.changePassword] 비밀번호 변경 완료. memberId={}", memberId)
        auditLogService.success(
            actorId = credential.memberId,
            actorType = AuditActorType.MEMBER,
            action = AuditAction.PASSWORD_CHANGE,
            targetType = AuditTargetType.MEMBER,
            targetId = memberId,
        )
    }

    private fun auditPasswordChangeFailure(memberId: UUID, reason: String) = auditLogService.failure(
        actorId = memberId,
        actorType = AuditActorType.MEMBER,
        action = AuditAction.PASSWORD_CHANGE,
        targetType = AuditTargetType.MEMBER,
        targetId = memberId.toString(),
        detail = """{"reason":"$reason"}""",
    )

    /** 비밀번호 초기화 확정. */
    fun confirmPasswordReset(request: PasswordResetConfirmRequest) {
        val tokenKey = PASSWORD_RESET_KEY_PREFIX + request.token
        val memberId = redisTemplate.opsForValue().get(tokenKey)?.let(UUID::fromString)
            ?: throw BusinessException(AuthResult.PASSWORD_RESET_TOKEN_INVALID)

        authMemberStore.resetPassword(memberId, passwordVerifier.encode(request.newPassword))
        redisTemplate.delete(tokenKey)

        log.info("[AuthService.confirmPasswordReset] 비밀번호 초기화 완료. memberId={}", memberId)
        auditLogService.success(
            actorId = memberId,
            actorType = AuditActorType.ANONYMOUS,
            action = AuditAction.PASSWORD_RESET_CONFIRM,
            targetType = AuditTargetType.MEMBER,
            targetId = memberId.toString(),
        )
    }

    /** 사용자가 스스로 비활성화(INACTIVE)한 계정을 다시 활성화한다. */
    fun reactivate(request: LoginRequest, site: LoginSite): MemberPrincipal {
        val principal = authMemberStore.reactivate(authenticate(request), site)

        log.info("[AuthService.reactivate] 계정 재활성화 완료. memberId={}", principal.id)
        auditLogService.success(
            actorId = principal.id,
            actorType = if (principal.memberType.isAdmin) AuditActorType.ADMIN else AuditActorType.MEMBER,
            action = AuditAction.MEMBER_REACTIVATE,
            targetType = AuditTargetType.MEMBER,
            targetId = principal.id.toString(),
        )
        return principal
    }
}
