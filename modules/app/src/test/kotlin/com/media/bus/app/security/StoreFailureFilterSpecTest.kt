package com.media.bus.app.security

import jakarta.servlet.FilterChain
import jakarta.servlet.ServletException
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.catchThrowable
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.springframework.dao.InvalidDataAccessApiUsageException
import org.springframework.dao.QueryTimeoutException
import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.mock.web.MockHttpServletResponse
import org.springframework.transaction.TransactionSystemException
import tools.jackson.databind.json.JsonMapper
import java.sql.SQLException
import java.sql.SQLTransientConnectionException

/** 필터 체인에서 나온 저장소 장애는 503으로 바꾸고 다른 예외는 건드리지 않는지 확인한다 */
@DisplayName("필터 체인의 저장소 장애 응답")
class StoreFailureFilterSpecTest {

    private val filter = SessionStoreFailureFilter(ErrorResponseWriter(JsonMapper()))

    private fun run(error: Exception): MockHttpServletResponse {
        val response = MockHttpServletResponse()
        filter.doFilter(MockHttpServletRequest(), response, FilterChain { _, _ -> throw error })

        return response
    }

    private fun assertUnavailable(error: Exception) {
        val response = run(error)

        assertThat(response.status).describedAs(error.toString()).isEqualTo(503)
        assertThat(response.contentAsString).contains("\"code\":\"00290\"")
    }

    @Test
    fun `DB 연결 실패가 그대로 나오면 503이다`() {
        listOf(
            SQLTransientConnectionException("Connection is not available"),
            SQLException("connection failure", "08006"),
            SQLException("terminating connection due to administrator command", "57P01"),
        ).forEach(::assertUnavailable)
    }

    @Test
    fun `DB 연결 실패를 원인으로 둔 예외도 503이다`() {
        val connectionFailure = SQLException("connection failure", "08006")

        listOf(
            ServletException("Request processing failed", connectionFailure),
            IllegalStateException("wrapped", connectionFailure),
            ServletException("Request processing failed", TransactionSystemException("commit failed", connectionFailure)),
        ).forEach(::assertUnavailable)
    }

    @Test
    fun `지금 처리하는 데이터 접근 예외는 종류와 상관없이 503이다`() {
        listOf(QueryTimeoutException("timeout"), InvalidDataAccessApiUsageException("usage")).forEach {
            assertUnavailable(it)
            assertUnavailable(ServletException("Request processing failed", it))
        }
    }

    @Test
    fun `저장소 장애가 아닌 예외는 같은 객체가 그대로 나간다`() {
        val uniqueViolation = SQLException("duplicate key", "23505")

        listOf(
            uniqueViolation,
            ServletException("Request processing failed", uniqueViolation),
            SQLException("undefined table", "42P01"),
            ServletException("other"),
            IllegalStateException("other"),
        ).forEach { error ->
            assertThat(catchThrowable { run(error) }).isSameAs(error)
        }
    }
}
