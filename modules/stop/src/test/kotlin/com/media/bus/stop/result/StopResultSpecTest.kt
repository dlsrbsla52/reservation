package com.media.bus.stop.result

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.springframework.http.HttpStatus

/** 일괄 등록이 돌려주는 결과 코드와 HTTP 상태를 고정한다 */
@DisplayName("정류소 일괄 등록 결과 코드")
class StopResultSpecTest {

    @Test
    fun `공공 API가 정류소를 모자라게 주면 S0031이고 409다`() {
        assertThat(StopResult.SEOUL_API_INCOMPLETE.code).isEqualTo("S0031")
        assertThat(StopResult.SEOUL_API_INCOMPLETE.httpStatus()).isEqualTo(HttpStatus.CONFLICT)
    }

    @Test
    fun `일괄 등록의 다른 결과 코드와 상태는 그대로다`() {
        val others = listOf(
            StopResult.BULK_REGISTER_IN_PROGRESS,
            StopResult.SEOUL_API_PARSE_FAIL,
            StopResult.SEOUL_API_ERROR,
            StopResult.BULK_REGISTER_ALL_REJECTED,
        )

        assertThat(others.map { it.code to it.httpStatus() }).containsExactly(
            "S0003" to HttpStatus.CONFLICT,
            "S0010" to HttpStatus.INTERNAL_SERVER_ERROR,
            "S0011" to HttpStatus.INTERNAL_SERVER_ERROR,
            "S0020" to HttpStatus.INTERNAL_SERVER_ERROR,
        )
    }
}
