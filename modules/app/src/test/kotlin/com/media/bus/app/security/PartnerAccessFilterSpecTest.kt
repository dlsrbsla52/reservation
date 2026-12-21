package com.media.bus.app.security

import com.media.bus.contract.entity.member.MemberType
import com.media.bus.contract.entity.member.Permission
import com.media.bus.contract.security.LoginSite
import com.media.bus.contract.security.MemberPrincipal
import com.media.bus.iam.auth.session.LoginSessionService
import io.mockk.every
import io.mockk.mockk
import jakarta.servlet.FilterChain
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.EnumSource
import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.mock.web.MockHttpServletResponse
import tools.jackson.databind.json.JsonMapper
import java.util.*

/** 인증 필터가 파트너에게 허용한 경로만 통과시키고, 파트너 경로에는 파트너만 들이는지 확인한다 */
@DisplayName("파트너 접근 제한 필터")
class PartnerAccessFilterSpecTest {

    private val loginSessionService = mockk<LoginSessionService> { every { findMember(any(), any()) } returns null }
    private val filter = SessionAuthenticationFilter(
        loginSessionService,
        ErrorResponseWriter(JsonMapper()),
        mockk(),
        exposeApiDocs = false,
        managementPort = { 8081 },
    )

    private var reachedMember: MemberPrincipal? = null

    private fun logIn(type: MemberType, passwordChangeRequired: Boolean = false) {
        every { loginSessionService.findMember(any(), LoginSite.ADMIN) } returns MemberPrincipal(
            UUID.randomUUID(),
            type,
            true,
            Permission.entries.toSet(),
            LoginSite.ADMIN,
            passwordChangeRequired,
        )
    }

    private fun request(
        method: String,
        path: String,
        site: LoginSite = LoginSite.ADMIN,
    ): MockHttpServletResponse {
        val request = MockHttpServletRequest(method, path).apply {
            servletPath = path
            addHeader(LoginSite.HEADER, site.headerValue)
        }
        val chain = FilterChain { req, _ -> reachedMember = req.getAttribute(MemberPrincipal.REQUEST_ATTRIBUTE_KEY) as? MemberPrincipal }
        reachedMember = null

        return MockHttpServletResponse().also { filter.doFilter(request, it, chain) }
    }

    private fun assertRejected(
        response: MockHttpServletResponse,
        status: Int,
        code: String,
    ) {
        assertThat(response.status).isEqualTo(status)
        assertThat(response.contentAsString).contains("\"code\":\"$code\"")
        assertThat(reachedMember).isNull()
    }

    @ParameterizedTest
    @CsvSource(
        "GET, /api/v1/partner",
        "GET, /api/v1/partner/me",
        "GET, /api/v1/partner/stops",
        "POST, /api/v1/partner/bookings",
        "DELETE, /api/v1/partner/bookings/0190aaaa-0000-7000-8000-000000000000",
        "GET, /api/v1/member/me",
        "POST, /api/v1/auth/password/change",
        "GET, /api/v1/auth/sessions",
        "DELETE, /api/v1/auth/sessions",
        "POST, /api/v1/auth/logout",
        "POST, /api/v1/auth/admin/logout",
    )
    fun `파트너는 파트너 API와 인증 API와 내 정보를 부를 수 있다`(method: String, path: String) {
        logIn(MemberType.PARTNER)

        request(method, path)

        assertThat(reachedMember?.memberType).isEqualTo(MemberType.PARTNER)
    }

    @ParameterizedTest
    @CsvSource(
        "GET, /api/v1/admin/members",
        "GET, /api/v1/admin/users/search",
        "GET, /api/v1/admin/sales/agency",
        "GET, /api/v1/admin/content/inquiry",
        "POST, /api/v1/admin/stop/simple",
        "GET, /api/v1/reservation",
        "POST, /api/v1/reservation",
        "GET, /api/v1/stop",
        "GET, /api/v1/stop/map/bounds",
        "GET, /api/v1/contract",
        "GET, /api/v1/content/no-such-path",
        "DELETE, /api/v1/member/withdraw",
        "POST, /api/v1/member/deactivate",
        "POST, /api/v1/member/modify",
        "POST, /api/v1/member/me",
        "GET, /api/v1/member",
    )
    fun `허용 목록에 없는 API는 모든 권한이 있는 파트너라도 403이다`(method: String, path: String) {
        logIn(MemberType.PARTNER)

        assertRejected(request(method, path), 403, "00230")
    }

    @ParameterizedTest
    @EnumSource(MemberType::class, names = ["PARTNER"], mode = EnumSource.Mode.EXCLUDE)
    fun `파트너가 아닌 회원은 관리자라도 파트너 API를 부르면 403이다`(type: MemberType) {
        logIn(type)

        assertRejected(request("GET", "/api/v1/partner/me"), 403, "00230")
        assertRejected(request("POST", "/api/v1/partner/bookings"), 403, "00230")
    }

    @Test
    fun `일반 사이트 헤더로 파트너 API를 부르면 로그인 여부와 상관없이 403이다`() {
        assertRejected(request("GET", "/api/v1/partner/me", LoginSite.USER), 403, "00230")

        logIn(MemberType.PARTNER)
        assertRejected(request("GET", "/api/v1/partner/me", LoginSite.USER), 403, "00230")
    }

    @Test
    fun `로그인하지 않고 파트너 API를 부르면 401이다`() {
        assertRejected(request("GET", "/api/v1/partner/me"), 401, "A0031")
    }

    @Test
    fun `파트너로 시작하는 다른 경로는 파트너 API로 보지 않는다`() {
        logIn(MemberType.PARTNER)

        assertThat(request("GET", "/api/v1/partners").status).isEqualTo(404)
        assertThat(reachedMember).isNull()
    }

    @Test
    fun `첫 비밀번호를 바꾸지 않은 파트너는 비밀번호 변경과 로그아웃과 내 정보만 부를 수 있다`() {
        logIn(MemberType.PARTNER, passwordChangeRequired = true)

        assertRejected(request("GET", "/api/v1/partner/me"), 403, "A0034")
        assertRejected(request("GET", "/api/v1/auth/sessions"), 403, "A0034")
        listOf("POST" to "auth/password/change", "POST" to "auth/admin/logout", "GET" to "member/me").forEach { (method, path) ->
            request(method, "/api/v1/$path")
            assertThat(reachedMember).describedAs(path).isNotNull
        }
    }
}
