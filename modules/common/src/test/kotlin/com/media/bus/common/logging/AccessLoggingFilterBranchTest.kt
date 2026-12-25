package com.media.bus.common.logging

import com.media.bus.common.test.CapturedLog
import com.media.bus.common.test.LogCapture
import jakarta.servlet.FilterChain
import jakarta.servlet.http.HttpServletResponse
import org.apache.logging.log4j.Level
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.catchThrowable
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.mock.web.MockHttpServletResponse

/**
 * ## 접근 로그의 드문 갈래
 *
 * 풀 수 없는 경로, `Error`로 끝난 요청, 느린 요청이 로그에 어떻게 남는지 확인한다.
 */
@DisplayName("AccessLoggingFilter — 드문 갈래")
class AccessLoggingFilterBranchTest {

    @Test
    fun `풀 수 없는 경로는 개인정보 경로로 보고 본문과 쿼리 값을 남기지 않는다`() {
        val body = """{"memberName":"테스트회원"}""".toByteArray()
        val request = MockHttpServletRequest("POST", "/api/v1/stop/%zz").apply {
            queryString = "keyword=테스트검색어"
            contentType = "application/json"
            setContent(body)
        }

        val messages = capture(request) { req, res ->
            req.inputStream.readAllBytes()
            (res as HttpServletResponse).status = 400
            res.contentType = "application/json"
            res.outputStream.write(body)
        }.map { it.message }

        assertThat(messages).hasSize(2).contains("START POST /api/v1/stop/%zz?keyword=***")
        assertThat(messages.last()).startsWith("ACCESS POST /api/v1/stop/%zz?keyword=*** -> 400")
        assertThat(messages.joinToString()).doesNotContain("테스트회원", "테스트검색어", "req=", "res=")
    }

    @Test
    fun `Error가 나가면 종류를 남기고 그대로 다시 던진다`() {
        val error = NoClassDefFoundError()
        var thrown: Throwable? = null

        val logs = LogCapture.of(AccessLoggingFilter::class) {
            thrown = catchThrowable { AccessLoggingFilter().doFilter(stopRequest(), MockHttpServletResponse()) { _, _ -> throw error } }
        }

        assertThat(thrown).isSameAs(error)
        assertThat(logs.access().message).contains("-> EXCEPTION(NoClassDefFoundError)").doesNotContain("-> 200")
    }

    @Test
    fun `1초 이상 걸린 요청은 WARN이고 끝에 SLOW가 붙는다`() {
        val access = capture(stopRequest()) { _, _ -> Thread.sleep(AccessLoggingFilter.SLOW_THRESHOLD_MS + 50) }.access()

        assertThat(access.level).isEqualTo(Level.WARN)
        assertThat(access.message).contains("-> 200").endsWith(" SLOW")
    }

    private fun stopRequest() = MockHttpServletRequest("GET", "/api/v1/stop")

    private fun capture(request: MockHttpServletRequest, chain: FilterChain): List<CapturedLog> =
        LogCapture.of(AccessLoggingFilter::class, Level.INFO) {
            AccessLoggingFilter().doFilter(request, MockHttpServletResponse(), chain)
        }

    private fun List<CapturedLog>.access(): CapturedLog = single { it.message.startsWith("ACCESS ") }
}
