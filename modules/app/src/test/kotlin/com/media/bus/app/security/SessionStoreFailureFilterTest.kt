package com.media.bus.app.security

import jakarta.servlet.FilterChain
import jakarta.servlet.ServletException
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.springframework.dao.QueryTimeoutException
import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.mock.web.MockHttpServletResponse
import tools.jackson.databind.json.JsonMapper

@DisplayName("SessionStoreFailureFilter")
class SessionStoreFailureFilterTest {

    private val filter = SessionStoreFailureFilter(ErrorResponseWriter(JsonMapper()))

    private fun run(error: Exception): MockHttpServletResponse {
        val response = MockHttpServletResponse().apply { addHeader("Access-Control-Allow-Origin", ORIGIN) }
        filter.doFilter(MockHttpServletRequest(), response, FilterChain { _, _ -> throw error })

        return response
    }

    @Test
    fun `세션 저장소 오류는 503으로 응답하고 앞서 정한 헤더는 남긴다`() {
        val timeout = QueryTimeoutException("Redis command timed out")

        listOf(timeout, ServletException("Request processing failed", timeout)).forEach { error ->
            val response = run(error)

            assertThat(response.status).isEqualTo(503)
            assertThat(response.contentAsString).contains("\"code\":\"00290\"")
            assertThat(response.getHeader("Access-Control-Allow-Origin")).isEqualTo(ORIGIN)
        }
    }

    @Test
    fun `세션 저장소와 무관한 오류는 그대로 던진다`() {
        assertThatThrownBy { run(ServletException("other")) }.isInstanceOf(ServletException::class.java)
        assertThatThrownBy { run(IllegalStateException("other")) }.isInstanceOf(IllegalStateException::class.java)
    }

    private companion object {

        const val ORIGIN = "http://localhost:3000"
    }
}
