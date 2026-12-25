package com.media.bus.stop.service

import com.media.bus.common.exceptions.BusinessException
import com.media.bus.stop.dto.response.StopBulkRegisterResult
import com.media.bus.stop.result.StopResult
import io.mockk.verify
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.catchThrowable
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import org.springframework.http.HttpStatus

/** 적재하는 동안 공공 API의 전체 건수가 바뀌어 마지막 페이지가 빌 때의 결과를 확인한다 */
@DisplayName("공공 API 정류소 일괄 등록의 전체 건수 다시 읽기")
class StopBulkRegisterRecountSpecTest {

    private val env = StopBulkTestEnv.h2()

    @AfterEach
    fun close() {
        env.close()
    }

    @ParameterizedTest
    @ValueSource(ints = [1, 4])
    fun `마지막 페이지가 비고 새 건수가 그 페이지 시작 번호보다 작으면 새 건수로 성공한다`(recounted: Int) {
        env.stubApi(2, listOf(6, recounted), listOf(bulkRow(1), bulkRow(2)), listOf(bulkRow(3), bulkRow(4)), emptyList())

        val result = env.service.registerAllFromPublicApi()

        assertThat(result).isEqualTo(StopBulkRegisterResult(4, 0, 0, 0, recounted))
        assertThat(env.savedStopNos()).containsExactly(bulkStopNo(1), bulkStopNo(2), bulkStopNo(3), bulkStopNo(4))
        verify(exactly = 2) { env.client.fetchTotalCount() }
        env.verifyLockReleased()
    }

    @ParameterizedTest
    @ValueSource(ints = [0, 5, 6, 7])
    fun `마지막 페이지가 비고 새 건수가 0이거나 그 페이지 시작 번호 이상이면 S0031(409)이고 앞 페이지는 남는다`(recounted: Int) {
        env.stubApi(2, listOf(6, recounted), listOf(bulkRow(1), bulkRow(2)), listOf(bulkRow(3), bulkRow(4)), emptyList())

        assertIncomplete()
        assertThat(env.savedStopNos()).containsExactly(bulkStopNo(1), bulkStopNo(2), bulkStopNo(3), bulkStopNo(4))
        verify(exactly = 2) { env.client.fetchTotalCount() }
        env.verifyLockReleased()
    }

    @Test
    fun `하나뿐인 페이지가 비면 새 건수가 줄었어도 S0031(409)이다`() {
        env.stubApi(2, listOf(2, 1), emptyList())

        assertIncomplete()
        assertThat(env.savedStopNos()).isEmpty()
        env.verifyLockReleased()
    }

    @Test
    fun `가운데 페이지가 비면 전체 건수를 다시 읽지 않고 S0031(409)이며 앞 페이지는 남는다`() {
        env.stubApi(2, listOf(6, 2), listOf(bulkRow(1), bulkRow(2)), emptyList(), listOf(bulkRow(5), bulkRow(6)))

        assertIncomplete()
        assertThat(env.savedStopNos()).containsExactly(bulkStopNo(1), bulkStopNo(2))
        verify(exactly = 1) { env.client.fetchTotalCount() }
        env.verifyLockReleased()
    }

    private fun assertIncomplete() {
        val thrown = catchThrowable { env.service.registerAllFromPublicApi() }

        assertThat(thrown).isInstanceOf(BusinessException::class.java)
        assertThat((thrown as BusinessException).result).isEqualTo(StopResult.SEOUL_API_INCOMPLETE)
        assertThat(thrown.httpStatus).isEqualTo(HttpStatus.CONFLICT)
    }
}
