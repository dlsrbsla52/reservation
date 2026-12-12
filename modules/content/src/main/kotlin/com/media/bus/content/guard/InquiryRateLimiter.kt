package com.media.bus.content.guard

import com.media.bus.common.exceptions.BusinessException
import com.media.bus.common.exceptions.ServiceException
import com.media.bus.content.result.ContentResult
import org.springframework.boot.context.properties.EnableConfigurationProperties
import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.data.redis.core.script.DefaultRedisScript
import org.springframework.stereotype.Component
import java.security.MessageDigest

/** 공개 온라인 문의 IP별 호출 제한 */
@Component
@EnableConfigurationProperties(InquiryProperties::class)
class InquiryRateLimiter(
    private val redisTemplate: StringRedisTemplate,
    private val properties: InquiryProperties,
) {

    fun check(clientIp: String?) {
        val digest = MessageDigest.getInstance("SHA-256").digest((clientIp ?: "unknown").toByteArray(Charsets.UTF_8))
            .toHexString()
        val allowed = try {
            redisTemplate.execute(
                SCRIPT,
                listOf("content:inquiry:ip:$digest"),
                properties.rateLimit.toString(),
                properties.rateWindow.seconds.toString(),
            )
        } catch (e: RuntimeException) {
            throw ServiceException(ContentResult.INQUIRY_RATE_LIMIT_UNAVAILABLE, e)
        } ?: throw ServiceException(ContentResult.INQUIRY_RATE_LIMIT_UNAVAILABLE)
        if (allowed == 0L) throw BusinessException(ContentResult.INQUIRY_RATE_LIMITED)
    }

    companion object {

        internal val SCRIPT = DefaultRedisScript(
            """
            local count = tonumber(redis.call('GET', KEYS[1]) or '0')
            if count >= tonumber(ARGV[1]) then return 0 end
            count = redis.call('INCR', KEYS[1])
            if count == 1 then redis.call('EXPIRE', KEYS[1], ARGV[2]) end
            return 1
            """.trimIndent(),
            Long::class.javaObjectType,
        )
    }
}
