package com.media.bus.iam.auth.guard

import com.media.bus.common.ratelimit.RateLimit
import org.springframework.boot.context.properties.ConfigurationProperties
import java.time.Duration

/** 인증 API 호출 한도 설정 */
@ConfigurationProperties(prefix = "iam.rate-limit")
data class AuthRateLimitProperties(
    val loginIp: RateLimit = RateLimit(20, Duration.ofMinutes(1)),
    val loginId: RateLimit = RateLimit(10, Duration.ofMinutes(5)),
    val passwordCheck: RateLimit = RateLimit(5, Duration.ofMinutes(5)),
    val registerIp: RateLimit = RateLimit(5, Duration.ofMinutes(10)),
    val passwordResetIp: RateLimit = RateLimit(5, Duration.ofMinutes(10)),
    val passwordResetTarget: RateLimit = RateLimit(3, Duration.ofHours(1)),
    val passwordResetTokenIp: RateLimit = RateLimit(10, Duration.ofMinutes(10)),
)
