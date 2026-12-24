package com.media.bus.iam.configuration

import com.media.bus.common.ratelimit.RedisRateLimiter
import com.media.bus.iam.auth.result.AuthResult
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.data.redis.core.StringRedisTemplate

/** 인증 API와 아이디 찾기가 함께 쓰는 호출 제한기 */
@Configuration
class RateLimitConfig {

    @Bean
    fun redisRateLimiter(redisTemplate: StringRedisTemplate): RedisRateLimiter =
        RedisRateLimiter(redisTemplate, "iam:rate-limit", AuthResult.RATE_LIMIT_UNAVAILABLE)
}
