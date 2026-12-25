package com.media.bus.iam.configuration

import com.media.bus.common.exceptions.ServiceException
import com.media.bus.common.ratelimit.RateLimit
import com.media.bus.iam.auth.result.AuthResult
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.catchThrowable
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.data.redis.core.script.RedisScript
import java.time.Duration

/** 인증 호출 제한기가 iam의 키 접두사와 결과 코드로 만들어지는지 확인한다 */
@DisplayName("인증 호출 제한기 설정")
class RateLimitConfigTest {

    private val redis = mockk<StringRedisTemplate>()
    private val limiter = RateLimitConfig().redisRateLimiter(redis)

    @Test
    fun `스크립트가 값을 돌려주지 않으면 iam 결과 코드의 서비스 예외이고 키는 iam 접두사로 시작한다`() {
        every { redis.execute(any<RedisScript<Long>>(), any<List<String>>(), "5", "60") } returns null

        val thrown = catchThrowable { limiter.tryConsume("login-ip", "203.0.113.7", RateLimit(5, Duration.ofMinutes(1))) }

        assertThat(thrown).isInstanceOfSatisfying(ServiceException::class.java) {
            assertThat(it.result).isEqualTo(AuthResult.RATE_LIMIT_UNAVAILABLE)
            assertThat(it.result.code).isEqualTo("A0028")
        }
        verify(exactly = 1) {
            redis.execute(any<RedisScript<Long>>(), match<List<String>> { it.single().startsWith("iam:rate-limit:login-ip:") }, "5", "60")
        }
    }
}
