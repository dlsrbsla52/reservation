package com.media.bus.common.ratelimit

import com.media.bus.common.exceptions.ServiceException
import com.media.bus.common.result.Result
import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.data.redis.core.script.DefaultRedisScript
import java.security.MessageDigest
import java.time.Duration

/** 호출 한도. [window] 동안 [count]번까지 허용하고, [count]가 0 이하이면 제한하지 않는다. */
data class RateLimit(
    val count: Int,
    val window: Duration,
)

/**
 * ## 호출 횟수를 Redis에서 세는 제한기
 *
 * 빈이 아니다. 모듈이 키 접두사와 결과 코드를 정해 직접 만든다. 한도를 넘었을 때의 응답(429 코드)도 모듈이 정한다.
 *
 * - 키는 `접두사:이름:대상의 SHA-256`이다. IP·아이디 같은 원문을 Redis에 남기지 않는다.
 * - Redis 예외는 그대로 내보낸다. 장애가 제한을 우회하게 하지 않는다.
 * - 스크립트가 값을 돌려주지 않으면 [unavailable]을 담은 [ServiceException]이다.
 */
class RedisRateLimiter(
    private val redisTemplate: StringRedisTemplate,
    private val keyPrefix: String,
    private val unavailable: Result,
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
        ) ?: throw ServiceException(unavailable)

        return allowed == 1L
    }

    /** 지금까지 센 횟수를 지운다. */
    fun reset(name: String, subject: String) {
        redisTemplate.delete(keyOf(name, subject))
    }

    private fun keyOf(name: String, subject: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(subject.toByteArray(Charsets.UTF_8)).toHexString()

        return "$keyPrefix:$name:$digest"
    }

    companion object {

        /** 읽기·증가·만료 설정을 한 번에 처리한다. 만료는 첫 호출에만 건다. */
        val SCRIPT: DefaultRedisScript<Long> = DefaultRedisScript(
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
