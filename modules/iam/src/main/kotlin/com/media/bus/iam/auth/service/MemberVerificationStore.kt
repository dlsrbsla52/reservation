package com.media.bus.iam.auth.service

import com.media.bus.common.exceptions.NoAuthenticationException
import com.media.bus.iam.auth.result.AuthResult
import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.stereotype.Component
import java.time.Duration
import java.util.*

/** 비밀번호로 본인을 다시 확인했다는 표시의 저장소 */
@Component
class MemberVerificationStore(
    private val redisTemplate: StringRedisTemplate,
) {

    /** 본인 확인을 마쳤다고 표시한다. 5분 동안만 통한다 */
    fun mark(memberId: UUID) {
        redisTemplate.opsForValue().set(keyOf(memberId), VERIFIED, TTL)
    }

    /** 본인 확인을 마치지 않았으면 거절한다 */
    fun requireVerified(memberId: UUID) {
        redisTemplate.opsForValue().get(keyOf(memberId)) ?: throw NoAuthenticationException(AuthResult.VERIFY_REQUIRED)
    }

    fun clear(memberId: UUID) {
        redisTemplate.delete(keyOf(memberId))
    }

    private fun keyOf(memberId: UUID): String = "member-verify:$memberId"

    private companion object {

        const val VERIFIED = "verified"
        val TTL: Duration = Duration.ofMinutes(5)
    }
}
