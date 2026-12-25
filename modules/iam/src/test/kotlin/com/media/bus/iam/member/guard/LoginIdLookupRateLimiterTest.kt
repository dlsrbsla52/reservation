package com.media.bus.iam.member.guard

import com.media.bus.common.exceptions.BusinessException
import com.media.bus.common.ratelimit.RateLimit
import com.media.bus.common.ratelimit.RedisRateLimiter
import com.media.bus.iam.auth.result.AuthResult
import com.media.bus.iam.member.dto.FindMeRequest
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.time.Duration

class LoginIdLookupRateLimiterTest {

    private val rateLimiter = mockk<RedisRateLimiter>()
    private val limiter = LoginIdLookupRateLimiter(rateLimiter)
    private val request = FindMeRequest("홍길동", "01000000000", "Dummy@example.test")

    @Test
    fun `IP는 1분, 각 연락처는 10분에 5번까지 따로 제한한다`() {
        every { rateLimiter.tryConsume(any(), any(), any()) } returns true

        limiter.check("192.0.2.1", request)

        verify(exactly = 1) { rateLimiter.tryConsume(any(), "192.0.2.1", RateLimit(5, Duration.ofMinutes(1))) }
        verify(exactly = 1) { rateLimiter.tryConsume(any(), "01000000000", RateLimit(5, Duration.ofMinutes(10))) }
        verify(exactly = 1) { rateLimiter.tryConsume(any(), "dummy@example.test", RateLimit(5, Duration.ofMinutes(10))) }
    }

    @Test
    fun `IP 제한 초과는 429이며 연락처 횟수를 쓰지 않는다`() {
        every { rateLimiter.tryConsume(any(), any(), any()) } returns false

        val error = assertThrows<BusinessException> { limiter.check("192.0.2.1", request) }

        assertThat(error.result).isEqualTo(AuthResult.LOGIN_ID_LOOKUP_RATE_LIMITED)
        assertThat(error.httpStatus.value()).isEqualTo(429)
        verify(exactly = 1) { rateLimiter.tryConsume(any(), any(), any()) }
    }
}
