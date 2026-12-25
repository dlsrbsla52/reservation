package com.media.bus.common.ratelimit

import com.media.bus.common.exceptions.ServiceException
import com.media.bus.common.result.type.CommonResult
import io.mockk.Called
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.catchThrowable
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.springframework.data.redis.RedisConnectionFailureException
import org.springframework.data.redis.core.StringRedisTemplate
import java.time.Duration

/** 호출 횟수 제한기가 지금 쓰는 키 형식과 장애 응답을 유지하는지 확인한다. */
@DisplayName("RedisRateLimiter")
class RedisRateLimiterSpecTest {

    private val redis = mockk<StringRedisTemplate>()
    private val limiter = RedisRateLimiter(redis, "iam:rate-limit", CommonResult.SERVICE_ERROR)
    private val limit = RateLimit(5, Duration.ofMinutes(1))

    @Test
    fun `한도가 0 이하이면 Redis를 부르지 않고 허용한다`() {
        listOf(0, -1).forEach { count ->
            assertThat(limiter.tryConsume("login-ip", SUBJECT, limit.copy(count = count))).isTrue()
        }

        verify { redis wasNot Called }
    }

    @Test
    fun `한도 안이면 true, 넘으면 false다`() {
        every { redis.execute(RedisRateLimiter.SCRIPT, listOf(LOGIN_KEY), "5", "60") } returnsMany listOf(1L, 0L)

        assertThat(limiter.tryConsume("login-ip", SUBJECT, limit)).isTrue()
        assertThat(limiter.tryConsume("login-ip", SUBJECT, limit)).isFalse()
    }

    @Test
    fun `키는 접두사와 이름 뒤에 원문 대신 SHA-256을 붙인 값이다`() {
        val inquiry = RedisRateLimiter(redis, "content:inquiry", CommonResult.SERVICE_ERROR)
        every { redis.execute(RedisRateLimiter.SCRIPT, any<List<String>>(), "5", "60") } returns 1L

        limiter.tryConsume("login-ip", SUBJECT, limit)
        inquiry.tryConsume("ip", SUBJECT, limit)

        verify(exactly = 1) { redis.execute(RedisRateLimiter.SCRIPT, listOf(LOGIN_KEY), "5", "60") }
        verify(exactly = 1) { redis.execute(RedisRateLimiter.SCRIPT, listOf("content:inquiry:ip:$SUBJECT_SHA256"), "5", "60") }
    }

    @Test
    fun `횟수를 지울 때도 셀 때와 같은 키를 쓴다`() {
        every { redis.delete(LOGIN_KEY) } returns true

        limiter.reset("login-ip", SUBJECT)

        verify(exactly = 1) { redis.delete(LOGIN_KEY) }
    }

    @Test
    fun `Redis 예외는 같은 객체가 그대로 나간다`() {
        val failure = RedisConnectionFailureException("테스트 장애")
        every { redis.execute(RedisRateLimiter.SCRIPT, any<List<String>>(), "5", "60") } throws failure

        assertThat(catchThrowable { limiter.tryConsume("login-ip", SUBJECT, limit) }).isSameAs(failure)
    }

    @Test
    fun `스크립트가 null을 돌려주면 넘겨받은 결과 코드의 서비스 예외다`() {
        every { redis.execute(RedisRateLimiter.SCRIPT, any<List<String>>(), "5", "60") } returns null

        val thrown = catchThrowable { limiter.tryConsume("login-ip", SUBJECT, limit) }

        assertThat(thrown).isInstanceOfSatisfying(ServiceException::class.java) {
            assertThat(it.result).isEqualTo(CommonResult.SERVICE_ERROR)
        }
    }

    private companion object {

        const val SUBJECT = "203.0.113.7"

        // SUBJECT의 SHA-256 hex. 구현과 같은 계산을 되풀이하지 않도록 값을 고정한다.
        const val SUBJECT_SHA256 = "fec52565aa0cf18f57d7cf5b3ac728503b8992d2d6f7d46da1d1201090902b02"
        const val LOGIN_KEY = "iam:rate-limit:login-ip:$SUBJECT_SHA256"
    }
}
