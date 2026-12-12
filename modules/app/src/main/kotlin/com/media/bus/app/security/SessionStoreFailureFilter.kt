package com.media.bus.app.security

import com.media.bus.common.result.type.CommonResult
import jakarta.servlet.FilterChain
import jakarta.servlet.ServletException
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.slf4j.LoggerFactory
import org.springframework.dao.DataAccessException
import org.springframework.http.HttpStatus
import org.springframework.web.filter.OncePerRequestFilter

/** 세션 저장소(Valkey)를 쓸 수 없을 때 로그아웃(401)으로 오해하지 않게 503으로 응답하는 필터 */
class SessionStoreFailureFilter(
    private val errorResponseWriter: ErrorResponseWriter,
) : OncePerRequestFilter() {

    private val log = LoggerFactory.getLogger(javaClass)

    override fun doFilterInternal(
        request: HttpServletRequest,
        response: HttpServletResponse,
        chain: FilterChain,
    ) {
        try {
            chain.doFilter(request, response)
        } catch (e: DataAccessException) {
            respondUnavailable(request, response, e)
        } catch (e: ServletException) {
            if (e.cause !is DataAccessException) throw e
            respondUnavailable(request, response, e)
        }
    }

    private fun respondUnavailable(
        request: HttpServletRequest,
        response: HttpServletResponse,
        error: Exception,
    ) {
        log.error("[SessionStoreFailureFilter] 세션 저장소 오류. {} {}", request.method, request.requestURI, error)
        errorResponseWriter.write(request, response, HttpStatus.SERVICE_UNAVAILABLE, CommonResult.SERVICE_UNAVAILABLE_FAIL)
    }
}
