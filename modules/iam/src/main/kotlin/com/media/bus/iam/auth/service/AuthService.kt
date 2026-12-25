package com.media.bus.iam.auth.service

import com.media.bus.common.exceptions.BaseException
import com.media.bus.common.exceptions.BusinessException
import com.media.bus.common.exceptions.NoAuthenticationException
import com.media.bus.common.exceptions.ServiceException
import com.media.bus.common.result.Result
import com.media.bus.common.result.type.CommonResult
import com.media.bus.contract.entity.member.MemberType
import com.media.bus.contract.security.LoginSite
import com.media.bus.contract.security.MemberPrincipal
import com.media.bus.iam.audit.AuditAction
import com.media.bus.iam.audit.AuditTargetType
import com.media.bus.iam.audit.auditDetail
import com.media.bus.iam.audit.entity.enumerated.AuditActorType
import com.media.bus.iam.audit.service.AuditLogService
import com.media.bus.iam.auth.dto.*
import com.media.bus.iam.auth.guard.AuthRateLimiter
import com.media.bus.iam.auth.guard.PasswordResetValidator
import com.media.bus.iam.auth.result.AuthResult
import com.media.bus.iam.auth.session.LoginSessionService
import com.media.bus.iam.support.cleanUpAfterCommit
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import java.security.MessageDigest
import java.util.*

/** 회원 인증/인가 비즈니스 로직 서비스 */
@Service
class AuthService(
    private val authMemberStore: AuthMemberStore,
    private val authTokenStore: AuthTokenStore,
    private val memberVerificationStore: MemberVerificationStore,
    private val loginSessionService: LoginSessionService,
    private val passwordVerifier: PasswordVerifier,
    private val authRateLimiter: AuthRateLimiter,
    private val passwordResetValidator: PasswordResetValidator,
    private val auditLogService: AuditLogService,
) {

    private val log = LoggerFactory.getLogger(javaClass)

    private val loginIdHashSalt = UUID.randomUUID()

    /** 회원가입 처리. */
    fun register(request: RegisterRequest, clientIp: String?) {
        authRateLimiter.checkRegister(clientIp)
        authMemberStore.validateRegistration(request)
        val encodedPassword = passwordVerifier.encode(request.password)
        val memberId = authMemberStore.register(request, encodedPassword, authTokenStore::issueEmailToken)

        log.info("[AuthService.register] 회원가입 완료. memberId={}", memberId)
    }

    /** 아이디와 비밀번호를 확인하고 로그인할 회원의 인증 정보를 돌려준다. */
    fun login(
        request: LoginRequest,
        site: LoginSite,
        clientIp: String?,
    ): MemberPrincipal =
        authenticate(request, clientIp, AuditAction.LOGIN) { authMemberStore.createPrincipal(it, site) }

    /** 비밀번호를 확인한 뒤 [onMatched]를 실행한다. 실패하면 사유를 감사 로그에 남기고, 호출 한도를 넘은 시도는 남기지 않는다. */
    private fun authenticate(
        request: LoginRequest,
        clientIp: String?,
        action: String,
        onMatched: (MemberCredential) -> MemberPrincipal,
    ): MemberPrincipal {
        authRateLimiter.checkLogin(clientIp, request.loginId)
        val credential = authMemberStore.findCredential(request.loginId)
        val principal = try {
            val matched = passwordVerifier.matches(request.password, credential?.passwordHash)
            if (credential == null || !matched) throw NoAuthenticationException(CommonResult.BAD_CREDENTIAL_FAIL)
            onMatched(credential)
        } catch (e: BaseException) {
            auditLoginFailure(action, request.loginId, credential?.memberId, e.result)
            throw e
        }
        cleanUpAfterCommit("로그인 횟수 지우기", principal.id) { authRateLimiter.clearLogin(request.loginId) }

        return principal
    }

    /** 아이디 칸에 비밀번호를 넣는 실수가 있으므로 입력한 아이디는 원문으로 남기지 않는다. */
    private fun auditLoginFailure(
        action: String,
        loginId: String,
        memberId: UUID?,
        reason: Result,
    ) = auditLogService.failure(
        actorId = null,
        actorType = AuditActorType.ANONYMOUS,
        action = action,
        targetType = AuditTargetType.MEMBER,
        targetId = memberId?.toString(),
        detail = if (memberId != null) auditDetail("reason" to reason.toString())
        else auditDetail("reason" to reason.toString(), "loginIdHash" to hashLoginId(loginId)),
    )

    /** 같은 아이디로 반복한 시도를 묶어 볼 수 있게 한다. 원문을 추측해 맞춰 볼 수 없도록 시작할 때마다 바뀌는 값을 섞는다. */
    private fun hashLoginId(loginId: String): String =
        MessageDigest.getInstance("SHA-256").digest("$loginIdHashSalt:$loginId".toByteArray()).toHexString().take(16)

    /** 이메일 인증 처리. 저장에 실패해도 다시 쓸 수 있도록 토큰은 저장한 뒤에 지운다. 지우지 못한 토큰을 다시 써도 결과가 같다. */
    fun verifyEmail(token: String) {
        val memberId = authTokenStore.findEmailMemberId(token) ?: throw NoAuthenticationException(CommonResult.EMAIL_TOKEN_INVALID_FAIL)
        authMemberStore.verifyEmail(memberId)
        cleanUpAfterCommit("이메일 인증 토큰 지우기", memberId) { authTokenStore.deleteEmailToken(token) }

        log.info("[AuthService.verifyEmail] 이메일 인증 완료. memberId={}", memberId)
    }

    /** 2차 본인 인증. */
    fun verifyMember(memberId: UUID, request: VerifyMemberRequest) {
        authRateLimiter.checkPassword(memberId)
        val credential = authMemberStore.findCredential(memberId)
            ?: throw NoAuthenticationException(CommonResult.USER_NOT_FOUND_FAIL)

        if (!passwordVerifier.matches(request.password, credential.passwordHash)) {
            throw NoAuthenticationException(CommonResult.AUTHENTICATION_FAIL)
        }

        authRateLimiter.clearPassword(memberId)
        memberVerificationStore.mark(memberId)

        log.info("[AuthService.verifyMember] 2차 본인 인증 성공. memberId={}", memberId)
    }

    /** 비밀번호 초기화 요청. 회원이 없어도 성공으로 응답해 가입 여부를 드러내지 않는다. */
    fun requestPasswordReset(request: PasswordResetRequest, clientIp: String?) {
        passwordResetValidator.validate(request)
        authRateLimiter.checkPasswordResetRequest(clientIp, request)

        val ticket = authMemberStore.findResettable(request)

        if (ticket == null || !authRateLimiter.allowPasswordResetMail(ticket.memberId)) {
            log.info(
                "[AuthService.requestPasswordReset] 토큰을 발급하지 않고 성공으로 응답. reason={}",
                if (ticket == null) "NO_RESETTABLE_MEMBER" else "MEMBER_LIMIT",
            )

            return
        }

        authTokenStore.issueResetToken(ticket)

        log.info("[AuthService.requestPasswordReset] 비밀번호 초기화 토큰 발급. memberId={}", ticket.memberId)
    }

    /** 비밀번호 초기화 토큰 유효성 확인. */
    fun verifyPasswordResetToken(token: String, clientIp: String?) {
        authRateLimiter.checkPasswordResetToken(clientIp)
        authTokenStore.findResetTicket(token) ?: throw BusinessException(AuthResult.PASSWORD_RESET_TOKEN_INVALID)
    }

    /** 로그인 상태에서 사용자가 직접 비밀번호를 변경한다. */
    fun changePassword(
        memberId: UUID,
        request: PasswordChangeRequest,
        memberType: MemberType = MemberType.MEMBER,
    ) {
        authRateLimiter.checkPassword(memberId)
        val credential = authMemberStore.findCredential(memberId)
            ?: throw ServiceException(AuthResult.MEMBER_NOT_FOUND)

        if (!passwordVerifier.matches(request.currentPassword, credential.passwordHash)) {
            auditPasswordChangeFailure(credential.memberId, memberType, "CURRENT_PASSWORD_MISMATCH")
            throw NoAuthenticationException(AuthResult.CURRENT_PASSWORD_MISMATCH)
        }

        if (request.newPassword == request.currentPassword) {
            auditPasswordChangeFailure(credential.memberId, memberType, "SAME_AS_CURRENT")
            throw BusinessException(AuthResult.NEW_PASSWORD_SAME_AS_CURRENT)
        }

        authMemberStore.changePassword(credential, passwordVerifier.encode(request.newPassword))

        log.info("[AuthService.changePassword] 비밀번호 변경 완료. memberId={}", memberId)
        auditLogService.success(
            actorId = memberId,
            actorType = AuditActorType.of(memberType),
            action = AuditAction.PASSWORD_CHANGE,
            targetType = AuditTargetType.MEMBER,
            targetId = memberId.toString(),
        )
        loginSessionService.endAllAfterCommit(memberId, "비밀번호 변경")
        cleanUpAfterCommit("비밀번호 확인 횟수 지우기", memberId) { authRateLimiter.clearPassword(memberId) }
    }

    private fun auditPasswordChangeFailure(
        memberId: UUID,
        memberType: MemberType,
        reason: String,
    ) = auditLogService.failure(
        actorId = memberId,
        actorType = AuditActorType.of(memberType),
        action = AuditAction.PASSWORD_CHANGE,
        targetType = AuditTargetType.MEMBER,
        targetId = memberId.toString(),
        detail = auditDetail("reason" to reason),
    )

    /** 비밀번호 초기화 확정. 저장에 실패해도 다시 쓸 수 있도록 토큰은 저장한 뒤에 지운다. 저장하면 인증 버전이 바뀌므로 같은 토큰은 한 번만 통한다. */
    fun confirmPasswordReset(request: PasswordResetConfirmRequest, clientIp: String?) {
        authRateLimiter.checkPasswordResetToken(clientIp)
        val ticket = authTokenStore.findResetTicket(request.token) ?: throw BusinessException(AuthResult.PASSWORD_RESET_TOKEN_INVALID)
        val memberId = ticket.memberId
        authMemberStore.resetPassword(ticket, passwordVerifier.encode(request.newPassword))
        cleanUpAfterCommit("비밀번호 재설정 토큰 지우기", memberId) { authTokenStore.deleteResetToken(request.token) }

        log.info("[AuthService.confirmPasswordReset] 비밀번호 초기화 완료. memberId={}", memberId)
        auditLogService.success(
            actorId = memberId,
            actorType = AuditActorType.ANONYMOUS,
            action = AuditAction.PASSWORD_RESET_CONFIRM,
            targetType = AuditTargetType.MEMBER,
            targetId = memberId.toString(),
        )
        loginSessionService.endAllAfterCommit(memberId, "비밀번호 재설정")
    }

    /** 사용자가 스스로 비활성화(INACTIVE)한 계정을 다시 활성화한다. */
    fun reactivate(
        request: LoginRequest,
        site: LoginSite,
        clientIp: String?,
    ): MemberPrincipal {
        val principal = authenticate(request, clientIp, AuditAction.MEMBER_REACTIVATE) { authMemberStore.reactivate(it, site) }

        log.info("[AuthService.reactivate] 계정 재활성화 완료. memberId={}", principal.id)
        auditLogService.success(
            actorId = principal.id,
            actorType = AuditActorType.of(principal.memberType),
            action = AuditAction.MEMBER_REACTIVATE,
            targetType = AuditTargetType.MEMBER,
            targetId = principal.id.toString(),
        )

        return principal
    }
}
