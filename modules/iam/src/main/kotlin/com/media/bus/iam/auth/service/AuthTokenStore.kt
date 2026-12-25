package com.media.bus.iam.auth.service

import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.stereotype.Component
import java.time.Duration
import java.util.*

/** 메일로 보내는 이메일 인증·비밀번호 재설정 토큰의 저장소. 토큰과 값은 로그에 남기지 않는다 */
@Component
class AuthTokenStore(
    private val redisTemplate: StringRedisTemplate,
) {

    /** 이메일 인증 토큰을 만들어 저장한다 */
    fun issueEmailToken(memberId: UUID) {
        redisTemplate.opsForValue().set(EMAIL_KEY_PREFIX + UUID.randomUUID(), memberId.toString(), EMAIL_TTL)
    }

    /** 이메일 인증 토큰의 회원 ID를 지우지 않고 읽는다. 없거나 읽을 수 없으면 null이다 */
    fun findEmailMemberId(token: String): UUID? =
        redisTemplate.opsForValue().get(EMAIL_KEY_PREFIX + token)?.let(::uuidOrNull)

    /** 다 쓴 이메일 인증 토큰을 지운다 */
    fun deleteEmailToken(token: String) {
        redisTemplate.delete(EMAIL_KEY_PREFIX + token)
    }

    /** 비밀번호 재설정 토큰을 만들어 저장한다 */
    fun issueResetToken(ticket: PasswordResetTicket) {
        redisTemplate.opsForValue().set(RESET_KEY_PREFIX + UUID.randomUUID(), ticket.toValue(), RESET_TTL)
    }

    /** 비밀번호 재설정 토큰의 내용을 지우지 않고 읽는다. 없거나 읽을 수 없으면 null이다 */
    fun findResetTicket(token: String): PasswordResetTicket? =
        redisTemplate.opsForValue().get(RESET_KEY_PREFIX + token)?.let(::ticketOrNull)

    /** 다 쓴 비밀번호 재설정 토큰을 지운다 */
    fun deleteResetToken(token: String) {
        redisTemplate.delete(RESET_KEY_PREFIX + token)
    }

    private fun PasswordResetTicket.toValue(): String = "$memberId$SEPARATOR$passwordRevision"

    private fun ticketOrNull(value: String): PasswordResetTicket? {
        val parts = value.split(SEPARATOR)
        if (parts.size != 2) return null
        val memberId = uuidOrNull(parts.first()) ?: return null
        val passwordRevision = uuidOrNull(parts.last()) ?: return null

        return PasswordResetTicket(memberId, passwordRevision)
    }

    private fun uuidOrNull(text: String): UUID? = try {
        UUID.fromString(text)
    } catch (_: IllegalArgumentException) {
        null
    }

    private companion object {

        const val EMAIL_KEY_PREFIX = "email-verify:"
        val EMAIL_TTL: Duration = Duration.ofHours(24)
        const val RESET_KEY_PREFIX = "password-reset:"
        val RESET_TTL: Duration = Duration.ofHours(1)
        const val SEPARATOR = ":"
    }
}

/** 재설정 토큰이 가리키는 회원과 토큰을 만들 때의 비밀번호 버전. 그 뒤에 비밀번호가 바뀌었으면 쓸 수 없다 */
data class PasswordResetTicket(
    val memberId: UUID,
    val passwordRevision: UUID,
)
