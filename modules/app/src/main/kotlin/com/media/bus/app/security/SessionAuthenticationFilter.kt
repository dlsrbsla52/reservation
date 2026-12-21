package com.media.bus.app.security

import com.media.bus.common.exceptions.BaseException
import com.media.bus.common.logging.MdcLoggingFilter
import com.media.bus.common.result.type.CommonResult
import com.media.bus.contract.security.LoginSite
import com.media.bus.contract.security.MemberPrincipal
import com.media.bus.iam.auth.result.AuthResult
import com.media.bus.iam.auth.session.LoginSessionService
import io.github.resilience4j.bulkhead.BulkheadFullException
import jakarta.servlet.FilterChain
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.slf4j.LoggerFactory
import org.slf4j.MDC
import org.springframework.http.HttpStatus
import org.springframework.web.filter.OncePerRequestFilter
import org.springframework.web.servlet.HandlerExceptionResolver
import org.springframework.web.util.UrlPathHelper

/** 공개 포트 세션 인증 필터 */
class SessionAuthenticationFilter(
    private val loginSessionService: LoginSessionService,
    private val errorResponseWriter: ErrorResponseWriter,
    private val exceptionResolver: HandlerExceptionResolver,
    private val exposeApiDocs: Boolean,
    private val managementPort: () -> Int?,
) : OncePerRequestFilter() {

    private val log = LoggerFactory.getLogger(javaClass)
    private val pathHelper = UrlPathHelper()

    override fun shouldNotFilter(request: HttpServletRequest): Boolean =
        managementPort()?.let { request.localPort == it } ?: false

    override fun doFilterInternal(
        request: HttpServletRequest,
        response: HttpServletResponse,
        chain: FilterChain,
    ) {
        val sanitized = TrustedHeaderStrippingRequest(request)
        val method = request.method
        val path = pathHelper.getPathWithinApplication(request)

        if (!ApiPathPolicy.isRoutable(path, exposeApiDocs)) {
            response.status = HttpServletResponse.SC_NOT_FOUND

            return
        }

        if (!ApiPathPolicy.usesSession(method, path)) {
            chain.doFilter(sanitized, response)

            return
        }

        val site = LoginSite.fromHeader(request.getHeader(LoginSite.HEADER))

        if (site == null) {
            log.warn("[SessionAuthenticationFilter] 사이트 헤더 없음. path={}", path)
            errorResponseWriter.write(request, response, HttpStatus.FORBIDDEN, AuthResult.SITE_HEADER_REQUIRED)

            return
        }

        if (!ApiPathPolicy.isSiteAllowed(method, path, site)) {
            log.warn("[SessionAuthenticationFilter] 다른 사이트의 요청 차단. site={}, path={}", site, path)
            errorResponseWriter.write(request, response, HttpStatus.FORBIDDEN, CommonResult.AUTHORIZATION_FAIL)

            return
        }

        if (ApiPathPolicy.startsSession(method, path)) {
            chain.doFilter(sanitized, response)

            return
        }

        val principal = try {
            loginSessionService.findMember(request, site)
        } catch (e: BulkheadFullException) {
            exceptionResolver.resolveException(request, response, null, e)

            return
        } catch (e: BaseException) {
            exceptionResolver.resolveException(request, response, null, e)

            return
        }

        if (principal == null) {
            errorResponseWriter.write(request, response, HttpStatus.UNAUTHORIZED, AuthResult.LOGIN_REQUIRED)

            return
        }

        if (ApiPathPolicy.isAdmin(path) && !principal.memberType.isAdmin) {
            log.warn(
                "[SessionAuthenticationFilter] 관리자가 아닌 회원 차단. memberId={}, memberType={}, path={}",
                principal.id,
                principal.memberType,
                path,
            )
            errorResponseWriter.write(request, response, HttpStatus.FORBIDDEN, CommonResult.AUTHORIZATION_FAIL)

            return
        }

        val partnerRuleKept = if (principal.memberType.isPartner) {
            ApiPathPolicy.isAllowedForPartner(method, path)
        } else {
            !ApiPathPolicy.isPartner(path)
        }

        if (!partnerRuleKept) {
            log.warn(
                "[SessionAuthenticationFilter] 파트너 접근 규칙 위반 차단. memberId={}, memberType={}, path={}",
                principal.id,
                principal.memberType,
                path,
            )
            errorResponseWriter.write(request, response, HttpStatus.FORBIDDEN, CommonResult.AUTHORIZATION_FAIL)

            return
        }

        if (principal.passwordChangeRequired && !ApiPathPolicy.isAllowedBeforePasswordChange(method, path)) {
            errorResponseWriter.write(request, response, HttpStatus.FORBIDDEN, AuthResult.PASSWORD_CHANGE_REQUIRED)

            return
        }

        sanitized.setAttribute(MemberPrincipal.REQUEST_ATTRIBUTE_KEY, principal)
        MDC.put(MdcLoggingFilter.MDC_MEMBER_ID, principal.id.toString())
        chain.doFilter(sanitized, response)
    }
}
