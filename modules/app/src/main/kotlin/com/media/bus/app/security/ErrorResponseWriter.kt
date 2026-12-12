package com.media.bus.app.security

import com.media.bus.common.result.Result
import com.media.bus.common.web.response.ErrorView
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.stereotype.Component
import tools.jackson.databind.json.JsonMapper
import java.time.Instant

/** 컨트롤러에 닿기 전에 필터가 끝내는 요청의 오류 응답을 쓴다 */
@Component
class ErrorResponseWriter(
    private val jsonMapper: JsonMapper,
) {

    /** 앞서 설정한 응답 헤더(CORS 등)는 그대로 두고 본문만 오류로 바꾼다. */
    fun write(
        request: HttpServletRequest,
        response: HttpServletResponse,
        status: HttpStatus,
        result: Result,
    ) {
        if (response.isCommitted) return
        val body = jsonMapper.writeValueAsBytes(
            ErrorView(
                code = result.code,
                message = result.message,
                status = status.value(),
                error = status.reasonPhrase,
                timestamp = Instant.now(),
                path = request.servletPath,
                errors = null,
            ),
        )
        response.resetBuffer()
        response.status = status.value()
        response.contentType = MediaType.APPLICATION_JSON_VALUE
        response.characterEncoding = Charsets.UTF_8.name()
        response.setContentLength(body.size)
        response.outputStream.write(body)
    }
}
