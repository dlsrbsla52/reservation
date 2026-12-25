package com.media.bus.stop.service

import com.media.bus.stop.dto.response.StopBulkRegisterResult
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.catchThrowable
import org.jetbrains.exposed.v1.exceptions.ExposedSQLException
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

/** 페이지 저장이 유니크 위반으로 실패할 때만 그 페이지를 한 번 더 저장하는지 확인한다. DB 오류는 H2에서 실제로 낸 것이다 */
@DisplayName("공공 API 정류소 일괄 등록의 페이지 다시 저장")
class StopBulkRegisterRetrySpecTest {

    private val env = StopBulkTestEnv.h2()
    private val persistService = mockk<StopBulkPersistService>()
    private val service = StopRegisterService(env.client, persistService, env.redisTemplate)
    private val firstPage = listOf(bulkRow(1), bulkRow(2))
    private val secondPage = listOf(bulkRow(3))

    @AfterEach
    fun close() {
        env.close()
    }

    @Test
    fun `유니크 위반 뒤 두 번째 저장이 성공하면 전체가 성공하고 두 번째 건수만 센다`() {
        env.stubApi(2, listOf(3), firstPage, secondPage)
        every { persistService.persistPage(firstPage) } throws uniqueViolation() andThen StopPagePersistResult(1, 0, 1, 0)
        every { persistService.persistPage(secondPage) } returns StopPagePersistResult(1, 0, 0, 0)

        val result = service.registerAllFromPublicApi()

        assertThat(result).isEqualTo(StopBulkRegisterResult(2, 0, 1, 0, 3))
        verify(exactly = 2) { persistService.persistPage(firstPage) }
        verify(exactly = 1) { persistService.persistPage(secondPage) }
        env.verifyLockReleased()
    }

    @Test
    fun `페이지마다 한 번씩 다시 저장할 수 있다`() {
        env.stubApi(2, listOf(3), firstPage, secondPage)
        every { persistService.persistPage(firstPage) } throws uniqueViolation() andThen StopPagePersistResult(1, 1, 0, 0)
        every { persistService.persistPage(secondPage) } throws uniqueViolation() andThen StopPagePersistResult(0, 1, 0, 0)

        val result = service.registerAllFromPublicApi()

        assertThat(result).isEqualTo(StopBulkRegisterResult(1, 2, 0, 0, 3))
        verify(exactly = 2) { persistService.persistPage(firstPage) }
        verify(exactly = 2) { persistService.persistPage(secondPage) }
    }

    @Test
    fun `두 번째도 유니크 위반이면 그 예외가 나가고 세 번 저장하지 않는다`() {
        val second = uniqueViolation()
        env.stubApi(2, listOf(3), firstPage, secondPage)
        every { persistService.persistPage(firstPage) } throws uniqueViolation() andThenThrows second

        assertThat(catchThrowable { service.registerAllFromPublicApi() }).isSameAs(second)
        verify(exactly = 2) { persistService.persistPage(any()) }
        env.verifyLockReleased()
    }

    @Test
    fun `유니크 위반이 아닌 DB 오류는 다시 저장하지 않는다`() {
        val failure = env.failureOfSaving(bulkStop(1, StopBulkTestEnv.UNSAVABLE_NAME))
        assertThat(failure.sqlState).startsWith("23").isNotEqualTo(UNIQUE_VIOLATION)

        assertNotRetried(failure)
    }

    @Test
    fun `DB 오류가 아닌 예외는 다시 저장하지 않는다`() {
        assertNotRetried(IllegalStateException("테스트 실패"))
    }

    private fun assertNotRetried(failure: Exception) {
        env.stubApi(2, listOf(3), firstPage, secondPage)
        every { persistService.persistPage(firstPage) } throws failure

        assertThat(catchThrowable { service.registerAllFromPublicApi() }).isSameAs(failure)
        verify(exactly = 1) { persistService.persistPage(any()) }
        env.verifyLockReleased()
    }

    /** 같은 정류소 ID를 두 번 저장해 낸 실제 유니크 위반 */
    private fun uniqueViolation(): ExposedSQLException = env.failureOfSaving(bulkStop(1), bulkStop(1)).also {
        assertThat(it.sqlState).isEqualTo(UNIQUE_VIOLATION)
    }

    private companion object {

        const val UNIQUE_VIOLATION = "23505"
    }
}
