package com.media.bus.iam.member.guard

import com.media.bus.common.exceptions.BusinessException
import com.media.bus.common.ratelimit.RateLimit
import com.media.bus.common.ratelimit.RedisRateLimiter
import com.media.bus.iam.auth.result.AuthResult
import com.media.bus.iam.member.dto.FindMeRequest
import com.media.bus.iam.support.normalizeEmail
import org.springframework.stereotype.Component
import java.time.Duration

/** 공개 아이디 찾기 호출 제한 */
@Component
class LoginIdLookupRateLimiter(
    private val rateLimiter: RedisRateLimiter,
) {

    fun check(clientIp: String?, request: FindMeRequest) {
        consume("ip", clientIp ?: "unknown", IP_LIMIT)
        request.phoneNumber?.takeIf { it.isNotBlank() }?.let { consume("phone", it.trim(), CONTACT_LIMIT) }
        request.email?.takeIf { it.isNotBlank() }?.let { consume("email", normalizeEmail(it), CONTACT_LIMIT) }
    }

    private fun consume(
        kind: String,
        subject: String,
        limit: RateLimit,
    ) {
        if (!rateLimiter.tryConsume("login-id-lookup-$kind", subject, limit)) {
            throw BusinessException(AuthResult.LOGIN_ID_LOOKUP_RATE_LIMITED)
        }
    }

    private companion object {

        val IP_LIMIT = RateLimit(5, Duration.ofMinutes(1))
        val CONTACT_LIMIT = RateLimit(5, Duration.ofMinutes(10))
    }
}
