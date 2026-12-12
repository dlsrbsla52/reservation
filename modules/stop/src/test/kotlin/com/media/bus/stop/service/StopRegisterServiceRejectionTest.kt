package com.media.bus.stop.service

import com.media.bus.common.exceptions.ServiceException
import com.media.bus.stop.client.SeoulBusApiClient
import com.media.bus.stop.dto.external.SeoulBusStopRow
import com.media.bus.stop.result.StopResult
import io.mockk.every
import io.mockk.mockk
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.data.redis.core.ValueOperations
import org.springframework.data.redis.core.script.RedisScript

/** 정류소 일괄 등록에서 **모든 행이 거부되면 실패**로 끝나는 계약. */
class StopRegisterServiceRejectionTest {

    private val valueOps = mockk<ValueOperations<String, String>>().also {
        every { it.setIfAbsent(any(), any(), any<java.time.Duration>()) } returns true
    }
    private val redisTemplate = mockk<StringRedisTemplate>().also {
        every { it.opsForValue() } returns valueOps
        every { it.execute(any<RedisScript<Long>>(), any<List<String>>(), *anyVararg()) } returns 1L
    }
    private val seoulBusApiClient = mockk<SeoulBusApiClient>().also {
        every { it.pageSize } returns 2
        every { it.fetchTotalCount() } returns 3
        every { it.fetchStops(1, 2) } returns listOf(row("10001"), row("10002"))
        every { it.fetchStops(3, 3) } returns listOf(row("10003"))
    }
    private val persistService = mockk<StopBulkPersistService>()
    private val service = StopRegisterService(seoulBusApiClient, persistService, redisTemplate)

    private fun row(stopsNo: String) = SeoulBusStopRow(stopsNo, "정류소", "127.0", "37.5", "100000001", "중앙차로")

    @Test
    fun `모든 행이 거부되면 500 S0020 으로 끝난다`() {
        every { persistService.persistPage(any()) } answers { StopPagePersistResult(0, 0, 0, firstArg<List<SeoulBusStopRow>>().size) }

        val ex = assertThrows<ServiceException> { service.registerAllFromPublicApi() }

        assertThat(ex.result).isEqualTo(StopResult.BULK_REGISTER_ALL_REJECTED)
    }

    @Test
    fun `일부만 거부되면 거부 건수를 담아 정상으로 끝난다`() {
        every { persistService.persistPage(any()) } returnsMany listOf(StopPagePersistResult(0, 0, 0, 2), StopPagePersistResult(1, 0, 0, 0))

        val result = service.registerAllFromPublicApi()

        assertThat(listOf(result.savedCount, result.failedCount, result.totalCount)).containsExactly(1, 2, 3)
    }
}
