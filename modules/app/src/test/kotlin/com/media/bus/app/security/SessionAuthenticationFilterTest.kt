package com.media.bus.app.security

import com.media.bus.common.exceptions.BusinessException
import com.media.bus.common.logging.MdcLoggingFilter
import com.media.bus.contract.entity.member.MemberType
import com.media.bus.contract.security.LoginSite
import com.media.bus.contract.security.MemberPrincipal
import com.media.bus.iam.auth.result.AuthResult
import com.media.bus.iam.auth.session.LoginSessionService
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import jakarta.servlet.FilterChain
import jakarta.servlet.http.HttpServletRequest
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import org.slf4j.MDC
import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.mock.web.MockHttpServletResponse
import org.springframework.web.servlet.HandlerExceptionResolver
import org.springframework.web.servlet.ModelAndView
import tools.jackson.databind.json.JsonMapper
import java.util.*

/** 공개 포트 인증 필터 테스트 */
@DisplayName("SessionAuthenticationFilter")
class SessionAuthenticationFilterTest {

    private val loginSessionService = mockk<LoginSessionService>()
    private val exceptionResolver = mockk<HandlerExceptionResolver> {
        every { resolveException(any(), any(), any(), any()) } returns ModelAndView()
    }
    private val filter = filter(exposeApiDocs = false)

    private var passed: HttpServletRequest? = null
    private var mdcMemberIdInChain: String? = null
    private val chain = FilterChain { req, _ ->
        passed = req as HttpServletRequest
        mdcMemberIdInChain = MDC.get(MdcLoggingFilter.MDC_MEMBER_ID)
    }

    @BeforeEach
    fun notLoggedIn() {
        every { loginSessionService.findMember(any(), any()) } returns null
    }

    @AfterEach
    fun clearMdc() = MDC.clear()

    private fun filter(exposeApiDocs: Boolean) = SessionAuthenticationFilter(
        loginSessionService,
        ErrorResponseWriter(JsonMapper()),
        exceptionResolver,
        exposeApiDocs,
        managementPort = { 8081 },
    )

    private fun logIn(
        type: MemberType,
        site: LoginSite,
        id: UUID = UUID.randomUUID(),
    ) {
        every { loginSessionService.findMember(any(), site) } returns MemberPrincipal(id, type, true, emptySet(), site)
    }

    private fun request(
        method: String,
        path: String,
        site: LoginSite? = null,
    ) =
        MockHttpServletRequest(method, path).apply {
            servletPath = path
            site?.let { addHeader("X-Site", it.headerValue) }
        }

    private fun run(request: MockHttpServletRequest): MockHttpServletResponse {
        passed = null

        return MockHttpServletResponse().also { filter.doFilter(request, it, chain) }
    }

    private fun attachedPrincipal(): MemberPrincipal? =
        passed?.getAttribute(MemberPrincipal.REQUEST_ATTRIBUTE_KEY) as? MemberPrincipal

    private fun assertRejected(
        response: MockHttpServletResponse,
        status: Int,
        code: String,
    ) {
        assertThat(response.status).isEqualTo(status)
        assertThat(response.contentAsString).contains("\"code\":\"$code\"")
        assertThat(passed).isNull()
    }

    @Nested
    @DisplayName("헤더 위조 차단")
    inner class ForgedHeaders {

        @Test
        fun `로그인하지 않고 X-User 헤더만 보내 보호 API 를 부르면 401`() {
            val req = request("GET", "/api/v1/member/me", LoginSite.USER).apply {
                addHeader("X-User-Id", UUID.randomUUID().toString())
                addHeader("X-User-Role", "ROLE_ADMIN_MASTER")
            }

            assertRejected(run(req), 401, "A0031")
        }

        @Test
        fun `다른 회원 X-User-Id 를 함께 보내도 로그인한 회원만 적용된다`() {
            val me = UUID.randomUUID()
            logIn(MemberType.MEMBER, LoginSite.USER, me)
            val req = request("POST", "/api/v1/auth/logout", LoginSite.USER).apply {
                addHeader("X-User-Id", UUID.randomUUID().toString())
            }

            run(req)

            assertThat(attachedPrincipal()?.id).isEqualTo(me)
            assertThat(passed?.getHeader("X-User-Id")).isNull()
            assertThat(mdcMemberIdInChain).isEqualTo(me.toString())
        }

        @Test
        fun `로그인한 요청이 보낸 X-User 헤더 5개는 컨트롤러에 보이지 않는다`() {
            val names = listOf("X-User-Id", "X-User-Login-Id", "X-User-Email", "X-User-Role", "X-User-Permissions")
            logIn(MemberType.MEMBER, LoginSite.USER)
            val req = request("GET", "/api/v1/member/me", LoginSite.USER).apply { names.forEach { addHeader(it, "forged") } }

            run(req)

            val seen = checkNotNull(passed)
            assertThat(names.mapNotNull { seen.getHeader(it) }).isEmpty()
            assertThat(names.flatMap { Collections.list(seen.getHeaders(it)) }).isEmpty()
            assertThat(Collections.list(seen.headerNames)).contains("X-Site").doesNotContainAnyElementsOf(names)
        }

        @Test
        fun `신뢰 헤더 6개를 대소문자와 무관하게 모두 숨긴다(X-Email-Verified 포함)`() {
            val req = request("POST", "/api/v1/auth/login", LoginSite.USER).apply {
                MemberPrincipal.TRUSTED_HEADERS.forEach { addHeader(it.lowercase(), "forged") }
                addHeader("X-Request-ID", "keep-me")
            }

            run(req)

            val names = Collections.list(checkNotNull(passed).headerNames).map { it.lowercase() }
            assertThat(names).doesNotContainAnyElementsOf(MemberPrincipal.TRUSTED_HEADERS.map { it.lowercase() })
            assertThat(checkNotNull(passed).getHeader("x-email-verified")).isNull()
            assertThat(checkNotNull(passed).getHeader("X-Request-ID")).isEqualTo("keep-me")
        }
    }

    @Nested
    @DisplayName("로그인 확인")
    inner class Login {

        @Test
        fun `로그인하지 않았으면 전용 코드로 401`() {
            assertRejected(run(request("GET", "/api/v1/member/me", LoginSite.USER)), 401, "A0031")
        }

        @Test
        fun `로그인한 회원은 보호 API 를 호출할 수 있다`() {
            logIn(MemberType.MEMBER, LoginSite.USER)

            run(request("GET", "/api/v1/member/me", LoginSite.USER))

            assertThat(attachedPrincipal()).isNotNull
        }

        @Test
        fun `Authorization 헤더로는 로그인할 수 없다`() {
            val req = request("GET", "/api/v1/member/me", LoginSite.USER).apply {
                addHeader("Authorization", "Bearer ${UUID.randomUUID()}")
            }

            assertRejected(run(req), 401, "A0031")
        }

        @Test
        fun `회원 정보를 확인하다 난 오류는 공통 예외 처리기에 맡긴다`() {
            val error = BusinessException(AuthResult.ROLE_NOT_FOUND)
            every { loginSessionService.findMember(any(), any()) } throws error

            run(request("GET", "/api/v1/member/me", LoginSite.USER))

            verify { exceptionResolver.resolveException(any(), any(), null, error) }
            assertThat(passed).isNull()
        }
    }

    @Nested
    @DisplayName("사이트 헤더(CSRF 방어)")
    inner class SiteHeader {

        @Test
        fun `사이트 헤더가 없으면 로그인한 회원이라도 403`() {
            logIn(MemberType.MEMBER, LoginSite.USER)

            assertRejected(run(request("POST", "/api/v1/reservation")), 403, "A0032")
            verify(exactly = 0) { loginSessionService.findMember(any(), any()) }
        }

        @Test
        fun `사이트 헤더가 없거나 모르는 값이면 로그인과 재활성화도 403`() {
            listOf("login", "reactivate", "admin/login", "admin/reactivate").forEach { path ->
                assertRejected(run(request("POST", "/api/v1/auth/$path")), 403, "A0032")
                val unknown = request("POST", "/api/v1/auth/$path").apply { addHeader("X-Site", "evil") }
                assertRejected(run(unknown), 403, "A0032")
            }
        }

        @Test
        fun `세션을 쓰지 않는 공개 API 는 사이트 헤더가 없어도 된다`() {
            listOf("POST" to "/api/v1/auth/register", "GET" to "/api/v1/auth/verify-email", "GET" to "/api/v1/content/notice")
                .forEach { (method, path) ->
                    run(request(method, path))
                    assertThat(passed).describedAs(path).isNotNull
                }
        }

        @Test
        fun `다른 사이트 헤더로는 로그인할 수 없다`() {
            assertRejected(run(request("POST", "/api/v1/auth/login", LoginSite.ADMIN)), 403, "00230")
            assertRejected(run(request("POST", "/api/v1/auth/admin/login", LoginSite.USER)), 403, "00230")
        }
    }

    @Nested
    @DisplayName("관리자 경계")
    inner class AdminBoundary {

        @Test
        fun `일반 사이트 로그인으로는 관리자 계정이라도 403`() {
            logIn(MemberType.MEMBER, LoginSite.USER)
            assertRejected(run(request("GET", "/api/v1/admin/members", LoginSite.USER)), 403, "00230")

            logIn(MemberType.ADMIN_MASTER, LoginSite.USER)
            assertRejected(run(request("GET", "/api/v1/admin/members", LoginSite.USER)), 403, "00230")
        }

        @Test
        fun `관리자 사이트 로그인이어도 관리자 유형이 아니면 403`() {
            logIn(MemberType.BUSINESS, LoginSite.ADMIN)

            assertRejected(run(request("GET", "/api/v1/admin/members", LoginSite.ADMIN)), 403, "00230")
        }

        @Test
        fun `관리자 사이트에 로그인한 관리자는 통과한다`() {
            logIn(MemberType.ADMIN_USER, LoginSite.ADMIN)

            run(request("GET", "/api/v1/admin/members", LoginSite.ADMIN))

            assertThat(attachedPrincipal()?.memberType).isEqualTo(MemberType.ADMIN_USER)
        }

        @Test
        fun `admin 으로 시작하는 다른 경로는 관리자 경로로 보지 않는다(라우트 밖이면 404)`() {
            assertThat(run(request("GET", "/api/v1/adminx", LoginSite.USER)).status).isEqualTo(404)
        }

        @Test
        fun `관리자 로그아웃은 로그인이 필요하다`() {
            assertRejected(run(request("POST", "/api/v1/auth/admin/logout", LoginSite.ADMIN)), 401, "A0031")
        }
    }

    @Nested
    @DisplayName("공개 경로와 라우트 허용 목록")
    inner class Routing {

        @Test
        fun `로그인은 로그인하지 않아도 부를 수 있다`() {
            run(request("POST", "/api/v1/auth/login", LoginSite.USER))
            assertThat(passed).isNotNull
            run(request("POST", "/api/v1/auth/admin/login", LoginSite.ADMIN))
            assertThat(passed).isNotNull
        }

        @Test
        fun `공개 경로는 메서드와 경로가 정확히 같아야 한다(접두 비교 금지)`() {
            assertThat(run(request("GET", "/api/v1/auth/login-history", LoginSite.USER)).status).isEqualTo(401)
            assertThat(run(request("GET", "/api/v1/auth/login", LoginSite.USER)).status).isEqualTo(401)
        }

        @Test
        fun `허용 prefix 밖의 경로는 로그인과 무관하게 404`() {
            logIn(MemberType.ADMIN_MASTER, LoginSite.ADMIN)
            listOf("/actuator/loggers", "/actuator/health", "/error", "/swagger-ui.html", "/api-docs", "/api/v1/internal/stop")
                .forEach { path ->
                    assertThat(run(request("GET", path, LoginSite.ADMIN)).status).describedAs(path).isEqualTo(404)
                    assertThat(passed).describedAs(path).isNull()
                }
        }

        @Test
        fun `문서 노출을 켜면 swagger 경로는 로그인 없이 통과한다`() {
            filter(exposeApiDocs = true).doFilter(request("GET", "/api-docs.yaml"), MockHttpServletResponse(), chain)
            assertThat(passed).isNotNull
        }

        @Test
        fun `관리 포트로 들어온 요청은 필터가 건너뛴다`() {
            run(request("GET", "/actuator/health").apply { localPort = 8081 })
            assertThat(passed).isNotNull
        }
    }
}
