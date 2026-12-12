package com.media.bus.iam.support

import io.mockk.*
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.springframework.data.redis.RedisConnectionFailureException
import org.springframework.data.redis.core.StringRedisTemplate
import java.time.Duration

class RedisRateLimiterTest {

    private val redis = mockk<StringRedisTemplate>()
    private val limiter = RedisRateLimiter(redis)
    private val limit = RateLimit(5, Duration.ofMinutes(1))

    @Test
    fun `한도와 시간을 넘기고 키에는 원문을 넣지 않는다`() {
        val keys = slot<List<String>>()
        every { redis.execute(RedisRateLimiter.SCRIPT, capture(keys), "5", "60") } returnsMany listOf(1L, 0L)

        assertThat(limiter.tryConsume("login-ip", "192.0.2.1", limit)).isTrue()
        assertThat(limiter.tryConsume("login-ip", "192.0.2.1", limit)).isFalse()
        assertThat(keys.captured.single()).contains("login-ip").doesNotContain("192.0.2.1")
    }

    @Test
    fun `한도가 0이면 Redis를 부르지 않고 허용한다`() {
        assertThat(limiter.tryConsume("login-ip", "192.0.2.1", limit.copy(count = 0))).isTrue()
        verify { redis wasNot Called }
    }

    @Test
    fun `Redis 장애는 제한을 우회하지 않는다`() {
        every { redis.execute(RedisRateLimiter.SCRIPT, any(), *anyVararg()) } throws RedisConnectionFailureException("테스트 장애")

        assertThrows<RedisConnectionFailureException> { limiter.tryConsume("login-ip", "192.0.2.1", limit) }
    }
}
