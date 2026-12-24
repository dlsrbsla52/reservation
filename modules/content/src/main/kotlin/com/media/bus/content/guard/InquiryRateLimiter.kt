package com.media.bus.content.guard

import com.media.bus.common.exceptions.BusinessException
import com.media.bus.common.exceptions.ServiceException
import com.media.bus.common.ratelimit.RateLimit
import com.media.bus.common.ratelimit.RedisRateLimiter
import com.media.bus.content.result.ContentResult
import org.springframework.boot.context.properties.EnableConfigurationProperties
import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.stereotype.Component

/** 공개 온라인 문의 IP별 호출 제한 */
@Component
@EnableConfigurationProperties(InquiryProperties::class)
class InquiryRateLimiter(
    redisTemplate: StringRedisTemplate,
    properties: InquiryProperties,
) {

    private val rateLimiter = RedisRateLimiter(redisTemplate, "content:inquiry", ContentResult.INQUIRY_RATE_LIMIT_UNAVAILABLE)

    private val limit = RateLimit(properties.rateLimit, properties.rateWindow)

    /** 한도를 넘으면 429 W0014, Redis에서 한도를 확인하지 못하면 500 W0015다 */
    fun check(clientIp: String?) {
        val allowed = try {
            rateLimiter.tryConsume("ip", clientIp ?: "unknown", limit)
        } catch (e: ServiceException) {
            throw e
        } catch (e: RuntimeException) {
            throw ServiceException(ContentResult.INQUIRY_RATE_LIMIT_UNAVAILABLE, e)
        }

        if (!allowed) throw BusinessException(ContentResult.INQUIRY_RATE_LIMITED)
    }
}
