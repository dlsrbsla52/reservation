package com.media.bus.common.logging

import com.media.bus.common.test.LogCapture
import jakarta.servlet.FilterChain
import jakarta.servlet.http.HttpServletResponse
import org.apache.logging.log4j.Level
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.ValueSource
import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.mock.web.MockHttpServletResponse

/**
 * ## 수수료·계약 요청의 접근 로그
 *
 * 수수료 API에는 요율과 변경 사유가, 계약 API에는 계약 이름과 금액이 오간다.
 * 요청이 실패하거나 DEBUG를 켜도 본문과 쿼리 값이 로그에 남지 않는지 확인한다.
 */
@DisplayName("AccessLoggingFilter 수수료·계약 경로")
class AccessLoggingFilterCommissionContractSpecTest {

    @ParameterizedTest
    @CsvSource(
        "GET, /api/v1/admin/commission",
        "POST, /api/v1/admin/commission",
        "PUT, /api/v1/admin/commission/0190aaaa-0000-7000-8000-000000000000",
        "POST, /api/v1/admin/commission/any/deeper/path",
        "GET, /api/v1/contract",
        "POST, /api/v1/contract",
        "GET, /api/v1/contract/me",
        "PUT, /api/v1/contract/0190aaaa-0000-7000-8000-000000000000/any",
    )
    fun `요청이 실패하거나 DEBUG여도 본문과 쿼리 값을 남기지 않는다`(method: String, path: String) {
        val failed = exchange(method, path, status = 400, level = Level.INFO)
        val debugged = exchange(method, path, status = 200, level = Level.DEBUG)

        assertThat(failed).hasSize(2).contains("START $method $path?keyword=***&size=***")
        assertThat(failed.last()).startsWith("ACCESS $method $path?keyword=***&size=*** -> 400")
        assertThat(debugged).hasSize(2).contains("START $method $path?keyword=***&size=***")
        assertThat(debugged.last()).startsWith("ACCESS $method $path?keyword=***&size=*** -> 200")
        assertThat((failed + debugged).joinToString("\n")).doesNotContain("테스트계약명", "테스트사유", "테스트검색어", "req=", "res=")
    }

    @ParameterizedTest
    @ValueSource(strings = ["/api/v1/contracts-x", "/api/v1/contracts-x/me", "/api/v1/admin/commissions", "/api/v1/admin/commissions/1"])
    fun `이름이 비슷할 뿐인 경로는 가림 경로가 아니다`(path: String) {
        assertThat(AccessLoggingFilter.isPersonalDataPath(path)).isFalse()
    }

    /** 내용이 든 쿼리·요청·응답을 필터에 흘려보내고 남은 로그를 돌려준다. */
    private fun exchange(
        method: String,
        path: String,
        status: Int,
        level: Level,
    ): List<String> {
        val body = """{"contractName":"테스트계약명","reason":"테스트사유"}""".toByteArray()
        val request = MockHttpServletRequest(method, path).apply {
            queryString = "keyword=테스트검색어&size=20"
            contentType = "application/json"
            setContent(body)
        }
        val chain = FilterChain { req, res ->
            req.inputStream.readAllBytes()
            (res as HttpServletResponse).status = status
            res.contentType = "application/json"
            res.outputStream.write(body)
        }

        return LogCapture.of(AccessLoggingFilter::class, level) {
            AccessLoggingFilter().doFilter(request, MockHttpServletResponse(), chain)
        }.map { it.message }
    }
}
