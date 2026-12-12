package com.media.bus.app.web

import com.media.bus.app.security.SiteSessionIdResolver
import com.media.bus.contract.security.LoginSite
import com.media.bus.contract.security.MemberPrincipal
import com.media.bus.iam.auth.session.LoginSession
import org.springframework.session.FindByIndexNameSessionRepository
import org.springframework.session.Session
import java.time.Duration
import java.time.Instant
import java.util.*

/** 로그인 절차 없이 세션을 만들고, 그 세션으로 요청할 때 붙일 헤더를 돌려준다 */
fun <S : Session> FindByIndexNameSessionRepository<S>.logIn(
    principal: MemberPrincipal,
    checkedAt: Instant = Instant.now(),
): Map<String, String> {
    val login = LoginSession(
        principal,
        UUID.randomUUID().toString(),
        null,
        null,
        Instant.now() + Duration.ofHours(1),
        checkedAt,
    )
    val session = createSession()
    login.toAttributes().forEach { (name, value) -> session.setAttribute(name, value) }
    save(session)

    return siteHeader(principal.site) + sessionCookie(principal.site, session.id)
}

/** 요청한 사이트를 알리는 헤더 */
fun siteHeader(site: LoginSite): Map<String, String> = mapOf(LoginSite.HEADER to site.headerValue)

/** 세션 ID를 담은 쿠키 헤더 */
fun sessionCookie(site: LoginSite, sessionId: String): Map<String, String> {
    val value = Base64.getEncoder().encodeToString(sessionId.toByteArray())

    return mapOf("Cookie" to "${SiteSessionIdResolver.cookieName(site, secure = false)}=$value")
}
