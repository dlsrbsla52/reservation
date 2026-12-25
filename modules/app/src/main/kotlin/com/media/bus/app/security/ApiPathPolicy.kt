package com.media.bus.app.security

import com.media.bus.contract.security.LoginSite

/** 공개 포트(8080) 경로 정책 */
object ApiPathPolicy {

    private val ROUTED_PREFIXES = listOf(
        "/api/v1/auth",
        "/api/v1/member",
        "/api/v1/admin",
        "/api/v1/partner",
        "/api/v1/stop",
        "/api/v1/reservation",
        "/api/v1/contract",
        "/api/v1/content",
    )

    private val API_DOC_PREFIXES = listOf("/swagger-ui", "/api-docs")
    private val API_DOC_PATHS = setOf("/swagger-ui.html", "/api-docs.yaml")

    private val PUBLIC_ENDPOINTS: Set<String> = setOf(
        "POST /api/v1/auth/register",
        "POST /api/v1/auth/login",
        "POST /api/v1/auth/admin/login",
        "POST /api/v1/auth/admin/reactivate",
        "POST /api/v1/auth/reactivate",
        "POST /api/v1/auth/password-reset/request",
        "POST /api/v1/auth/password-reset/verify",
        "POST /api/v1/auth/password-reset/confirm",
        "GET /api/v1/auth/verify-email",
        "POST /api/v1/member/find/me",
        "GET /api/v1/content/portfolio",
        "GET /api/v1/content/portfolio/detail",
        "GET /api/v1/content/notice",
        "GET /api/v1/content/notice/detail",
        "GET /api/v1/content/faq",
        "POST /api/v1/content/inquiry",
    )

    private val SESSION_START_ENDPOINTS: Set<String> = setOf(
        "POST /api/v1/auth/login",
        "POST /api/v1/auth/reactivate",
        "POST /api/v1/auth/admin/login",
        "POST /api/v1/auth/admin/reactivate",
    )

    private val BEFORE_PASSWORD_CHANGE_ENDPOINTS: Set<String> = setOf(
        "POST /api/v1/auth/password/change",
        "POST /api/v1/auth/logout",
        "POST /api/v1/auth/admin/logout",
        "GET /api/v1/member/me",
    )

    private const val ADMIN_PREFIX = "/api/v1/admin"
    private const val ADMIN_AUTH_PREFIX = "/api/v1/auth/admin"
    private const val PARTNER_PREFIX = "/api/v1/partner"
    private const val AUTH_PREFIX = "/api/v1/auth"
    private const val MY_INFO_ENDPOINT = "GET /api/v1/member/me"

    val ADMIN_SITE_PREFIXES = listOf(ADMIN_PREFIX, ADMIN_AUTH_PREFIX, PARTNER_PREFIX)

    fun isRoutable(path: String, exposeApiDocs: Boolean): Boolean =
        ROUTED_PREFIXES.any { matchesPrefix(path, it) } || (exposeApiDocs && isApiDoc(path))

    fun isApiDoc(path: String): Boolean =
        path in API_DOC_PATHS || API_DOC_PREFIXES.any { matchesPrefix(path, it) }

    fun isPublic(method: String, path: String): Boolean = "$method $path" in PUBLIC_ENDPOINTS

    fun isAdmin(path: String): Boolean = matchesPrefix(path, ADMIN_PREFIX)

    fun isPartner(path: String): Boolean = matchesPrefix(path, PARTNER_PREFIX)

    /** 파트너가 부를 수 있는 API인지 확인한다. 여기에 없는 경로는 새로 생겨도 막힌다. */
    fun isAllowedForPartner(method: String, path: String): Boolean =
        isPartner(path) || matchesPrefix(path, AUTH_PREFIX) || "$method $path" == MY_INFO_ENDPOINT

    /** 비밀번호를 바꿔야 하는 회원도 부를 수 있는 API인지 확인한다. */
    fun isAllowedBeforePasswordChange(method: String, path: String): Boolean = "$method $path" in BEFORE_PASSWORD_CHANGE_ENDPOINTS

    /** 로그인 세션을 만드는 공개 API인지 확인한다. */
    fun startsSession(method: String, path: String): Boolean = "$method $path" in SESSION_START_ENDPOINTS

    /** 로그인 세션을 읽거나 만드는 API인지 확인한다. 아니면 Valkey가 멈춰도 동작해야 한다. */
    fun usesSession(method: String, path: String): Boolean =
        startsSession(method, path) || !(isPublic(method, path) || isApiDoc(path))

    /** 이 사이트에서 부를 수 있는 API인지 확인한다. 두 사이트가 함께 쓰는 API는 모두 허용한다. */
    fun isSiteAllowed(
        method: String,
        path: String,
        site: LoginSite,
    ): Boolean = when {
        ADMIN_SITE_PREFIXES.any { matchesPrefix(path, it) } -> site == LoginSite.ADMIN
        startsSession(method, path) -> site == LoginSite.USER
        else -> true
    }

    private fun matchesPrefix(path: String, prefix: String): Boolean =
        path == prefix || path.startsWith("$prefix/")
}
