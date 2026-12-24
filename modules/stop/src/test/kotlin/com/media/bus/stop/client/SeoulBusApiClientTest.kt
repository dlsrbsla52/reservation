package com.media.bus.stop.client

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable

/** 서울 공공 API 실제 연결 통합 테스트. 환경변수 `SEOUL_API_LIVE_TEST=true`와 `SEOUL_API_KEY`를 줄 때만 돈다 */
@EnabledIfEnvironmentVariable(named = "SEOUL_API_LIVE_TEST", matches = "true")
class SeoulBusApiClientTest {

    private lateinit var client: SeoulBusApiClient

    @BeforeEach
    fun setUp() {
        val apiKey = System.getenv("SEOUL_API_KEY")
        assumeTrue(!apiKey.isNullOrBlank(), "SEOUL_API_KEY 환경변수가 없어 실제 API 연결 테스트를 건너뜁니다.")
        client = SeoulBusApiClient(SeoulApiProperties(key = apiKey))
    }

    @Test
    fun `fetchTotalCount_실제_API_연결_확인`() {
        val totalCount = client.fetchTotalCount()

        assertThat(totalCount).isGreaterThan(0)
        println("총 정류소 수: $totalCount")
    }

    @Test
    fun `fetchStops_첫번째_페이지_조회`() {
        val stops = client.fetchStops(1, 10)

        assertThat(stops).isNotEmpty()
        assertThat(stops.size).isLessThanOrEqualTo(10)
        println("조회된 정류소: ${stops.size}개")
        stops.forEach { println("  - $it") }
    }
}
