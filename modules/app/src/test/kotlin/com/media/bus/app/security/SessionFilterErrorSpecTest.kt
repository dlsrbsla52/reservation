package com.media.bus.app.security

import com.media.bus.common.exceptions.BusinessException
import com.media.bus.common.logging.MdcLoggingFilter
import com.media.bus.contract.entity.member.MemberType
import com.media.bus.contract.security.LoginSite
import com.media.bus.contract.security.MemberPrincipal
import com.media.bus.iam.auth.result.AuthResult
import com.media.bus.iam.auth.session.LoginSessionService
import io.github.resilience4j.bulkhead.Bulkhead
import io.github.resilience4j.bulkhead.BulkheadFullException
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import jakarta.servlet.FilterChain
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.catchThrowable
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import org.slf4j.MDC
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.data.redis.RedisConnectionFailureException
import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.mock.web.MockHttpServletResponse
import org.springframework.web.servlet.HandlerExceptionResolver
import org.springframework.web.servlet.ModelAndView
import tools.jackson.databind.json.JsonMapper
import java.sql.SQLException
import java.util.*

/** 로그인 확인 중 난 오류의 처리 위치와 403으로 막힌 요청의 로그 회원 ID를 확인한다 */
@DisplayName("인증 필터의 오류 처리와 로그 회원 ID")
class SessionFilterErrorSpecTest {

    private val loginSessionService = mockk<LoginSessionService>()
    private val exceptionResolver = mockk<HandlerExceptionResolver>()
    private val errorResponseWriter = ErrorResponseWriter(JsonMapper())
    private val filter = SessionAuthenticationFilter(
        loginSessionService,
        errorResponseWriter,
        exceptionResolver,
        exposeApiDocs = false,
        managementPort = { 8081 },
    )

    private var chainCalls = 0
    private val chain = FilterChain { _, _ -> chainCalls++ }

    @BeforeEach
    fun clearMdcBefore() = MDC.clear()

    @AfterEach
    fun clearMdcAfter() = MDC.clear()

    private fun request(
        method: String,
        path: String,
        site: LoginSite,
    ) = MockHttpServletRequest(method, path).apply {
        servletPath = path
        addHeader(LoginSite.HEADER, site.headerValue)
    }

    private fun myInfoRequest() = request("GET", "/api/v1/member/me", LoginSite.USER)

    @Nested
    @DisplayName("회원 확인 중 오류")
    inner class LookupFailure {

        @Test
        fun `동시 요청 한도 초과는 공통 예외 처리기에 맡긴다`() = assertResolved(bulkheadFull())

        @Test
        fun `업무 예외는 공통 예외 처리기에 맡긴다`() = assertResolved(BusinessException(AuthResult.ROLE_NOT_FOUND))

        @Test
        fun `연결 장애가 아닌 SQL 오류는 공통 예외 처리기에 맡긴다`() = assertResolved(sqlFailure())

        @Test
        fun `예상하지 못한 오류는 공통 예외 처리기에 맡긴다`() = assertResolved(IllegalStateException("테스트 오류"))

        @Test
        fun `공통 예외 처리기가 처리하지 못하면 원래 예외가 그대로 나간다`() {
            val errors = listOf(
                bulkheadFull(),
                BusinessException(AuthResult.ROLE_NOT_FOUND),
                sqlFailure(),
                IllegalStateException("테스트 오류"),
            )

            errors.forEach { error ->
                givenLookupFails(error)
                every { exceptionResolver.resolveException(any(), any(), any(), any()) } returns null

                val thrown = catchThrowable { filter.doFilter(myInfoRequest(), MockHttpServletResponse(), chain) }

                assertThat(thrown).isSameAs(error)
                assertThat(chainCalls).isZero()
            }
        }

        @Test
        fun `저장소 접근 오류는 공통 예외 처리기를 거치지 않고 그대로 나간다`() {
            listOf(RedisConnectionFailureException("테스트 장애"), DataIntegrityViolationException("테스트 오류")).forEach { error ->
                givenLookupFails(error)

                val thrown = catchThrowable { filter.doFilter(myInfoRequest(), MockHttpServletResponse(), chain) }

                assertThat(thrown).isSameAs(error)
            }

            assertThat(chainCalls).isZero()
            verify(exactly = 0) { exceptionResolver.resolveException(any(), any(), any(), any()) }
        }

        @Test
        fun `세션 저장소 연결 장애는 바깥 필터가 503으로 응답한다`() {
            givenLookupFails(RedisConnectionFailureException("테스트 장애"))
            val response = MockHttpServletResponse()

            SessionStoreFailureFilter(errorResponseWriter).doFilter(myInfoRequest(), response) { req, res -> filter.doFilter(req, res, chain) }

            assertThat(response.status).isEqualTo(503)
            assertThat(response.contentAsString).contains("\"code\":\"00290\"")
            assertThat(chainCalls).isZero()
            verify(exactly = 0) { exceptionResolver.resolveException(any(), any(), any(), any()) }
        }

        private fun assertResolved(error: Exception) {
            givenLookupFails(error)
            every { exceptionResolver.resolveException(any(), any(), any(), any()) } returns ModelAndView()

            val thrown = catchThrowable { filter.doFilter(myInfoRequest(), MockHttpServletResponse(), chain) }

            assertThat(thrown).isNull()
            assertThat(chainCalls).isZero()
            verify(exactly = 1) { exceptionResolver.resolveException(any(), any(), any(), any()) }
            verify(exactly = 1) { exceptionResolver.resolveException(any(), any(), any(), error) }
        }

        private fun givenLookupFails(error: Exception) {
            every { loginSessionService.findMember(any(), any()) } throws error
        }

        private fun bulkheadFull() = BulkheadFullException.createBulkheadFullException(Bulkhead.ofDefaults("spec"))

        private fun sqlFailure() = SQLException("테스트 오류", "42601")
    }

    @Nested
    @DisplayName("막힌 요청의 로그 회원 ID")
    inner class BlockedMemberId {

        @Test
        fun `회원 유형이 부족해 관리자 경로에서 막혀도 회원 ID가 남는다`() =
            assertForbiddenWithMemberId(MemberType.BUSINESS, "GET", "/api/v1/admin/members", "00230")

        @Test
        fun `파트너가 허용되지 않은 경로에서 막혀도 회원 ID가 남는다`() =
            assertForbiddenWithMemberId(MemberType.PARTNER, "GET", "/api/v1/stop", "00230")

        @Test
        fun `파트너가 아닌 회원이 파트너 경로에서 막혀도 회원 ID가 남는다`() =
            assertForbiddenWithMemberId(MemberType.ADMIN_MASTER, "GET", "/api/v1/partner/me", "00230")

        @Test
        fun `비밀번호를 바꾸지 않아 막혀도 회원 ID가 남는다`() = assertForbiddenWithMemberId(
            MemberType.ADMIN_USER,
            "GET",
            "/api/v1/admin/members",
            "A0034",
            passwordChangeRequired = true,
        )

        @Test
        fun `로그인하지 않은 401에는 회원 ID가 없다`() {
            every { loginSessionService.findMember(any(), any()) } returns null
            val response = MockHttpServletResponse()

            filter.doFilter(myInfoRequest(), response, chain)

            assertThat(response.status).isEqualTo(401)
            assertThat(MDC.get(MdcLoggingFilter.MDC_MEMBER_ID)).isNull()
        }

        private fun assertForbiddenWithMemberId(
            type: MemberType,
            method: String,
            path: String,
            code: String,
            passwordChangeRequired: Boolean = false,
        ) {
            val member = MemberPrincipal(UUID.randomUUID(), type, true, emptySet(), LoginSite.ADMIN, passwordChangeRequired)
            every { loginSessionService.findMember(any(), LoginSite.ADMIN) } returns member
            val response = MockHttpServletResponse()

            filter.doFilter(request(method, path, LoginSite.ADMIN), response, chain)

            assertThat(response.status).isEqualTo(403)
            assertThat(response.contentAsString).contains("\"code\":\"$code\"")
            assertThat(chainCalls).isZero()
            assertThat(MDC.get(MdcLoggingFilter.MDC_MEMBER_ID)).isEqualTo(member.id.toString())
        }
    }
}
