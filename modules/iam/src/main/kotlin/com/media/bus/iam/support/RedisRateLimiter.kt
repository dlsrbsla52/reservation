package com.media.bus.iam.support

import com.media.bus.common.exceptions.ServiceException
import com.media.bus.iam.auth.result.AuthResult
import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.data.redis.core.script.DefaultRedisScript
import org.springframework.stereotype.Component
import java.security.MessageDigest
import java.time.Duration

/** 호출 한도. [window] 동안 [count]번까지 허용하고, [count]가 0이면 제한하지 않는다. */
data class RateLimit(
    val count: Int,
    val window: Duration,
)

/** 호출 횟수를 Redis에서 세는 제한기. 키에는 IP·아이디 같은 원문 대신 SHA-256을 쓴다. */
@Component
class RedisRateLimiter(
    private val redisTemplate: StringRedisTemplate,
) {

    /** 한도 안이면 횟수를 하나 쓰고 true를 돌려준다. 한도를 넘은 뒤의 호출은 세지 않아 [RateLimit.window]가 지나면 풀린다. */
    fun tryConsume(
        name: String,
        subject: String,
        limit: RateLimit,
    ): Boolean {
        if (limit.count <= 0) return true
        val allowed = redisTemplate.execute(
            SCRIPT,
            listOf(keyOf(name, subject)),
            limit.count.toString(),
            limit.window.toSeconds().toString(),
        ) ?: throw ServiceException(AuthResult.RATE_LIMIT_UNAVAILABLE)

        return allowed == 1L
    }

    /** 지금까지 센 횟수를 지운다. */
    fun reset(name: String, subject: String) {
        redisTemplate.delete(keyOf(name, subject))
    }

    private fun keyOf(name: String, subject: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(subject.toByteArray(Charsets.UTF_8)).toHexString()

        return "iam:rate-limit:$name:$digest"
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
