package com.media.bus.stop.service

import com.media.bus.common.exceptions.BusinessException
import com.media.bus.stop.client.SeoulBusApiClient
import com.media.bus.stop.dto.external.SeoulBusStopRow
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.data.redis.core.ValueOperations
import org.springframework.data.redis.core.script.RedisScript
import org.springframework.http.HttpStatus

/** 정류소 일괄 등록의 **동시 실행 방지** 계약. */
class StopRegisterServiceLockTest {

    private val valueOps = mockk<ValueOperations<String, String>>()
    private val redisTemplate = mockk<StringRedisTemplate>().also {
        every { it.opsForValue() } returns valueOps
        every { it.execute(any<RedisScript<Long>>(), any<List<String>>(), *anyVararg()) } returns 1L
    }
    private val seoulBusApiClient = mockk<SeoulBusApiClient>()
    private val persistService = mockk<StopBulkPersistService>()
    private val service = StopRegisterService(seoulBusApiClient, persistService, redisTemplate)

    @Test
    fun `이미 실행 중이면 409 를 던지고 공공 API 를 호출하지 않는다`() {
        every { valueOps.setIfAbsent(any(), any(), any<java.time.Duration>()) } returns false

        assertThatThrownBy { service.registerAllFromPublicApi() }
            .isInstanceOf(BusinessException::class.java)
            .extracting("httpStatus").isEqualTo(HttpStatus.CONFLICT)
        verify(exactly = 0) { seoulBusApiClient.fetchTotalCount() }
    }

    @Test
    fun `락을 잡으면 실행하고 끝나면 자기 락을 해제한다`() {
        every { valueOps.setIfAbsent(any(), any(), any<java.time.Duration>()) } returns true
        every { seoulBusApiClient.fetchTotalCount() } returns 1
        every { seoulBusApiClient.pageSize } returns 1000
        every { seoulBusApiClient.fetchStops(1, 1) } returns
            listOf(SeoulBusStopRow("900000001", "가나 정류장", "127.0", "37.5", "90001", "중앙차로"))
        every { persistService.persistPage(any()) } returns StopPagePersistResult(1, 0, 0, 0)

        val result = service.registerAllFromPublicApi()

        assertThat(result.totalCount).isEqualTo(1)
        verify {
            redisTemplate.execute(any<org.springframework.data.redis.core.script.RedisScript<Long>>(), listOf("stop:bulk-register:lock"), any())
        }
    }

    @Test
    fun `작업이 실패해도 락을 해제한다`() {
        every { valueOps.setIfAbsent(any(), any(), any<java.time.Duration>()) } returns true
        every { seoulBusApiClient.fetchTotalCount() } throws IllegalStateException("공공 API 장애")

        assertThatThrownBy { service.registerAllFromPublicApi() }.isInstanceOf(IllegalStateException::class.java)
        verify {
            redisTemplate.execute(any<org.springframework.data.redis.core.script.RedisScript<Long>>(), listOf("stop:bulk-register:lock"), any())
        }
    }
}
