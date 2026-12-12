package com.media.bus.app.security

import com.media.bus.contract.security.LoginSite
import com.media.bus.iam.auth.session.LoginSessionProperties
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.springframework.session.web.http.CookieHttpSessionIdResolver
import org.springframework.session.web.http.DefaultCookieSerializer
import org.springframework.session.web.http.HttpSessionIdResolver
import org.springframework.web.util.UrlPathHelper

/** 요청한 사이트(`X-Site` 헤더)의 쿠키에서만 세션 ID를 읽고 쓰는 리졸버 */
class SiteSessionIdResolver(
    cookieSecure: Boolean,
    properties: LoginSessionProperties,
) : HttpSessionIdResolver {

    private val pathHelper = UrlPathHelper()

    private val resolvers = LoginSite.entries.associateWith { site ->
        CookieHttpSessionIdResolver().apply { setCookieSerializer(cookieSerializer(site, cookieSecure, properties)) }
    }

    /** 사이트 헤더가 없거나 세션이 필요 없는 공개 API면 찾지 않는다. 형식이 다른 값은 Redis 키로 쓰이지 않게 버린다. */
    override fun resolveSessionIds(request: HttpServletRequest): List<String> {
        val path = pathHelper.getPathWithinApplication(request)
        if (!ApiPathPolicy.usesSession(request.method, path)) return emptyList()

        return resolverOf(request)?.resolveSessionIds(request).orEmpty().filter(SESSION_ID_FORMAT::matches)
    }

    override fun setSessionId(
        request: HttpServletRequest,
        response: HttpServletResponse,
        sessionId: String,
    ) {
        resolverOf(request)?.setSessionId(request, response, sessionId)
    }

    override fun expireSession(request: HttpServletRequest, response: HttpServletResponse) {
        resolverOf(request)?.expireSession(request, response)
    }

    private fun resolverOf(request: HttpServletRequest): HttpSessionIdResolver? =
        LoginSite.fromHeader(request.getHeader(LoginSite.HEADER))?.let(resolvers::getValue)

    companion object {

        private const val HOST_PREFIX = "__Host-"
        private val SESSION_ID_FORMAT = Regex("[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}")

        /** 사이트별 쿠키 이름. HTTPS에서는 다른 서브도메인이 덮어쓰지 못하게 `__Host-`를 붙인다. */
        fun cookieName(site: LoginSite, secure: Boolean): String {
            val name = when (site) {
                LoginSite.USER -> "mbus_session"
                LoginSite.ADMIN -> "mbus_admin_session"
            }

            return if (secure) HOST_PREFIX + name else name
        }

        /** 일반 쿠키는 최대 로그인 시간까지 남고, 관리자 쿠키는 브라우저를 닫으면 지워진다. */
        private fun cookieSerializer(
            site: LoginSite,
            secure: Boolean,
            properties: LoginSessionProperties,
        ) =
            DefaultCookieSerializer().apply {
                setCookieName(cookieName(site, secure))
                setCookiePath("/")
                setUseHttpOnlyCookie(true)
                setUseSecureCookie(secure)
                setSameSite("Strict")

                if (site == LoginSite.USER) {
                    setCookieMaxAge(properties.user.maxLifetime.toSeconds().toInt())
                }
            }
    }
}
