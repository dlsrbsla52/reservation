package com.media.bus.iam.auth.guard

import com.media.bus.common.exceptions.BusinessException
import com.media.bus.common.ratelimit.RateLimit
import com.media.bus.common.ratelimit.RedisRateLimiter
import com.media.bus.iam.auth.dto.PasswordResetRequest
import com.media.bus.iam.auth.result.AuthResult
import com.media.bus.iam.support.normalizeEmail
import org.springframework.boot.context.properties.EnableConfigurationProperties
import org.springframework.stereotype.Component
import java.util.*

/** 인증 API 호출 제한. 비밀번호 대입과 메일 폭탄을 막는다. 비싼 비밀번호 계산보다 먼저 부른다. */
@Component
@EnableConfigurationProperties(AuthRateLimitProperties::class)
class AuthRateLimiter(
    private val rateLimiter: RedisRateLimiter,
    private val limits: AuthRateLimitProperties,
) {

    /** 로그인과 재활성화는 모두 비밀번호가 맞는지 알려 주므로 횟수를 함께 센다. */
    fun checkLogin(clientIp: String?, loginId: String) {
        consume("login-ip", clientIp.orUnknown(), limits.loginIp)
        consume(LOGIN_ID, loginId, limits.loginId)
    }

    /** 로그인에 성공하면 아이디 횟수만 지운다. IP 횟수를 지우면 본인 계정으로 로그인해 가며 남의 계정을 계속 시도할 수 있다. */
    fun clearLogin(loginId: String) = rateLimiter.reset(LOGIN_ID, loginId)

    /** 본인 확인과 비밀번호 변경은 모두 현재 비밀번호를 묻으므로 횟수를 함께 센다. */
    fun checkPassword(memberId: UUID) = consume(PASSWORD_CHECK, memberId.toString(), limits.passwordCheck)

    fun clearPassword(memberId: UUID) = rateLimiter.reset(PASSWORD_CHECK, memberId.toString())

    fun checkRegister(clientIp: String?) = consume("register-ip", clientIp.orUnknown(), limits.registerIp)

    fun checkPasswordResetRequest(clientIp: String?, request: PasswordResetRequest) {
        consume("password-reset-ip", clientIp.orUnknown(), limits.passwordResetIp)
        request.loginId?.takeIf { it.isNotBlank() }
            ?.let { consume("password-reset-login-id", it, limits.passwordResetTarget) }
        request.email?.takeIf { it.isNotBlank() }
            ?.let { consume("password-reset-email", normalizeEmail(it), limits.passwordResetTarget) }
    }

    /** 찾은 회원에게 메일을 더 보내도 되는지 확인한다. 429로 알리면 그 회원이 있다는 사실이 드러나므로 예외를 던지지 않는다. */
    fun allowPasswordResetMail(memberId: UUID): Boolean =
        rateLimiter.tryConsume("password-reset-member", memberId.toString(), limits.passwordResetTarget)

    fun checkPasswordResetToken(clientIp: String?) =
        consume("password-reset-token-ip", clientIp.orUnknown(), limits.passwordResetTokenIp)

    private fun consume(
        name: String,
        subject: String,
        limit: RateLimit,
    ) {
        if (!rateLimiter.tryConsume(name, subject, limit)) throw BusinessException(AuthResult.RATE_LIMITED)
    }

    private fun String?.orUnknown() = this ?: "unknown"

    private companion object {

        const val LOGIN_ID = "login-id"
        const val PASSWORD_CHECK = "password-check"
    }
}
