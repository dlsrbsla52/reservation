package com.media.bus.reservation.reservation.hold

import com.media.bus.reservation.slot.StopSlot
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.junit.jupiter.api.Timeout
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory
import org.springframework.data.redis.core.StringRedisTemplate
import java.time.Duration
import java.util.*
import java.util.concurrent.TimeUnit

/** 게이트를 놓고 확정하는 Lua 스크립트의 토큰 비교 (실제 Valkey 필요, 기본 비활성) */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@EnabledIfEnvironmentVariable(named = "RESERVATION_IT_REDIS_PORT", matches = ".+")
@Timeout(60)
@DisplayName("선점 게이트의 소유 토큰 Valkey 검증")
class StopHoldGateRedisIT {

    private val properties = HoldProperties(gateTtl = Duration.ofSeconds(30), occupiedCacheTtl = Duration.ofSeconds(300))

    private lateinit var redisConnection: LettuceConnectionFactory
    private lateinit var redis: StringRedisTemplate
    private lateinit var gate: StopHoldGate

    @BeforeAll
    fun setUp() {
        redisConnection = LettuceConnectionFactory("localhost", System.getenv("RESERVATION_IT_REDIS_PORT").toInt())
        redisConnection.afterPropertiesSet()
        redisConnection.start()
        redis = StringRedisTemplate(redisConnection)
        gate = StopHoldGate(redis, properties)
    }

    @AfterAll
    fun tearDown() = redisConnection.destroy()

    @Test
    fun `게이트를 잃은 요청이 늦게 놓아도 다음 요청의 게이트는 풀리지 않는다`() {
        val stopId = UUID.randomUUID()
        val (late, current) = lateAndCurrent(stopId)

        gate.leave(late)

        assertThat(redis.opsForValue().get(current.key)).isEqualTo(current.token)
        assertThat(gate.tryEnter(stopId, StopSlot.DEFAULT_NO)).isNull()
    }

    @Test
    fun `자기 게이트를 놓으면 다음 요청이 바로 들어온다`() {
        val stopId = UUID.randomUUID()
        val pass = enter(stopId)

        gate.leave(pass)

        assertThat(redis.opsForValue().get(pass.key)).isNull()
        assertThat(enter(stopId).token).isNotNull().isNotEqualTo(pass.token)
    }

    @Test
    fun `게이트를 잃은 요청이 늦게 확정해도 남의 게이트 시간은 늘지 않고 자기 게이트면 점유 시간으로 늘어난다`() {
        val (late, current) = lateAndCurrent(UUID.randomUUID())

        gate.confirm(late)
        val afterLate = remainingMillis(current)
        gate.confirm(current)
        val afterCurrent = remainingMillis(current)

        assertThat(afterLate).isPositive().isLessThanOrEqualTo(properties.gateTtl.toMillis())
        assertThat(afterCurrent).isGreaterThan(properties.gateTtl.toMillis())
        assertThat(redis.opsForValue().get(current.key)).isEqualTo(current.token)
    }

    /** 앞 요청의 게이트가 시간이 지나 사라지고 다음 요청이 같은 광고면의 게이트를 얻은 상태로 만든다 */
    private fun lateAndCurrent(stopId: UUID): Pair<StopHoldGate.Pass, StopHoldGate.Pass> {
        val late = enter(stopId)
        redis.delete(late.key)

        return late to enter(stopId)
    }

    private fun enter(stopId: UUID): StopHoldGate.Pass = checkNotNull(gate.tryEnter(stopId, StopSlot.DEFAULT_NO))

    private fun remainingMillis(pass: StopHoldGate.Pass): Long = checkNotNull(redis.getExpire(pass.key, TimeUnit.MILLISECONDS))
}
