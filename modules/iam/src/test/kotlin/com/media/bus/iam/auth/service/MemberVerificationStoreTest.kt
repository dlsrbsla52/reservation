package com.media.bus.iam.auth.service

import com.media.bus.common.exceptions.NoAuthenticationException
import com.media.bus.iam.auth.result.AuthResult
import io.mockk.*
import org.assertj.core.api.Assertions.assertThatCode
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.data.redis.core.ValueOperations
import java.time.Duration
import java.util.*

@DisplayName("본인 확인 표시 저장소")
class MemberVerificationStoreTest {

    private val valueOps = mockk<ValueOperations<String, String>>()
    private val redisTemplate = mockk<StringRedisTemplate> { every { opsForValue() } returns valueOps }
    private val store = MemberVerificationStore(redisTemplate)

    private val memberId = UUID.randomUUID()
    private val key = "member-verify:$memberId"

    @Test
    fun `본인 확인 표시를 5분 동안 남긴다`() {
        every { valueOps.set(any(), any(), any<Duration>()) } just Runs

        store.mark(memberId)

        verify(exactly = 1) { valueOps.set(key, "verified", Duration.ofMinutes(5)) }
    }

    @Test
    fun `표시가 있으면 통과한다`() {
        every { valueOps.get(key) } returns "verified"

        assertThatCode { store.requireVerified(memberId) }.doesNotThrowAnyException()
    }

    @Test
    fun `표시가 없으면 본인 확인이 필요하다고 거절한다`() {
        every { valueOps.get(key) } returns null

        assertThatThrownBy { store.requireVerified(memberId) }
            .isInstanceOf(NoAuthenticationException::class.java)
            .extracting("result").isEqualTo(AuthResult.VERIFY_REQUIRED)
    }

    @Test
    fun `표시를 지운다`() {
        every { redisTemplate.delete(key) } returns true

        store.clear(memberId)

        verify(exactly = 1) { redisTemplate.delete(key) }
    }
}
