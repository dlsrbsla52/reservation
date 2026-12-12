package com.media.bus.app.security

import com.media.bus.contract.security.LoginSite
import com.media.bus.iam.auth.session.LoginSessionProperties
import jakarta.servlet.http.Cookie
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.mock.web.MockHttpServletResponse
import java.util.*

@DisplayName("SiteSessionIdResolver")
class SiteSessionIdResolverTest {

    private val resolver = SiteSessionIdResolver(cookieSecure = true, LoginSessionProperties())

    private val userId = UUID.randomUUID().toString()
    private val adminId = UUID.randomUUID().toString()

    private fun encode(value: String) = Base64.getEncoder().encodeToString(value.toByteArray())

    private fun request(
        site: String?,
        userCookie: String = userId,
        method: String = "GET",
        path: String = "/api/v1/member/me",
    ) = MockHttpServletRequest(method, path).apply {
        setCookies(
            Cookie("__Host-mbus_session", encode(userCookie)),
            Cookie("__Host-mbus_admin_session", encode(adminId)),
        )
        site?.let { addHeader("X-Site", it) }
    }

    private fun setCookie(site: String): String {
        val response = MockHttpServletResponse()
        resolver.setSessionId(request(site), response, UUID.randomUUID().toString())

        return response.getHeader("Set-Cookie").orEmpty()
    }

    @Test
    fun `사이트 헤더에 맞는 쿠키만 읽는다`() {
        assertThat(resolver.resolveSessionIds(request("user"))).containsExactly(userId)
        assertThat(resolver.resolveSessionIds(request("admin"))).containsExactly(adminId)
    }

    @Test
    fun `사이트 헤더가 없거나 모르는 값이면 쿠키가 있어도 읽지 않는다`() {
        assertThat(resolver.resolveSessionIds(request(null))).isEmpty()
        assertThat(resolver.resolveSessionIds(request("evil"))).isEmpty()
    }

    @Test
    fun `세션이 필요 없는 공개 API에서는 쿠키가 있어도 읽지 않는다`() {
        val register = request("user", method = "POST", path = "/api/v1/auth/register")
        val login = request("user", method = "POST", path = "/api/v1/auth/login")

        assertThat(resolver.resolveSessionIds(register)).isEmpty()
        assertThat(resolver.resolveSessionIds(login)).containsExactly(userId)
    }

    @ParameterizedTest
    @ValueSource(strings = ["", "not-a-uuid", "expires:11111111-1111-1111-1111-111111111111", "*"])
    fun `UUID 형식이 아닌 세션 ID는 버린다`(value: String) {
        assertThat(resolver.resolveSessionIds(request("user", userCookie = value))).isEmpty()
    }

    @Test
    fun `쿠키는 스크립트가 읽을 수 없고 HTTPS와 같은 사이트 요청에만 붙는다`() {
        listOf("user", "admin").forEach { site ->
            assertThat(setCookie(site)).contains("Path=/", "Secure", "HttpOnly", "SameSite=Strict").doesNotContain("Domain")
        }
    }

    @Test
    fun `일반 쿠키는 30일 남고 관리자 쿠키는 브라우저를 닫으면 지워진다`() {
        assertThat(setCookie(LoginSite.USER.headerValue)).startsWith("__Host-mbus_session=").contains("Max-Age=2592000")
        assertThat(setCookie(LoginSite.ADMIN.headerValue)).startsWith("__Host-mbus_admin_session=").doesNotContain("Max-Age")
    }

    @Test
    fun `세션이 끝나면 같은 속성으로 쿠키를 지운다`() {
        val response = MockHttpServletResponse()

        resolver.expireSession(request("user"), response)

        assertThat(response.getHeader("Set-Cookie"))
            .startsWith("__Host-mbus_session=;")
            .contains("Max-Age=0", "Path=/", "Secure")
    }
}
