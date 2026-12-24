package com.media.bus.common.web.response

import com.fasterxml.jackson.annotation.JsonInclude
import com.media.bus.common.result.Result
import org.springframework.http.HttpStatus
import java.time.Instant

/**
 * ## API 에러 응답 래퍼
 *
 * 컨트롤러의 예외는 `ExceptionAdvisor`가, 필터가 끝내는 요청은 `app`의 `ErrorResponseWriter`가 [of]로 만든다.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
data class ErrorView(
    val code: String,
    val message: String,
    val status: Int,
    val error: String,
    val timestamp: Instant,
    val path: String,
    val errors: List<FieldErrorDetail>?,
) {

    data class FieldErrorDetail(
        val field: String,
        val message: String?,
    )

    companion object {

        /** 현재 시각으로 오류 응답을 만든다. [message]를 주지 않으면 [result]의 메시지를 쓴다. */
        fun of(
            status: HttpStatus,
            result: Result,
            path: String,
            message: String? = null,
            errors: List<FieldErrorDetail>? = null,
        ): ErrorView = ErrorView(
            code = result.code,
            message = message ?: result.message,
            status = status.value(),
            error = status.reasonPhrase,
            timestamp = Instant.now(),
            path = path,
            errors = errors,
        )
    }
}
