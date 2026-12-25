package com.media.bus.app.security

import com.media.bus.common.exceptions.BusinessException
import com.media.bus.common.result.type.CommonResult
import jakarta.servlet.FilterChain
import jakarta.servlet.ReadListener
import jakarta.servlet.ServletInputStream
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletRequestWrapper
import jakarta.servlet.http.HttpServletResponse
import org.springframework.core.Ordered
import org.springframework.core.annotation.Order
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Component
import org.springframework.web.filter.OncePerRequestFilter
import java.io.BufferedReader
import java.io.InputStreamReader

/** 본문이 1MB를 넘는 요청을 413으로 거절하는 필터. 이미지는 저장소에 직접 올리므로 이 서버에는 JSON만 온다. */
@Component
@Order(RequestBodyLimitFilter.ORDER)
class RequestBodyLimitFilter(
    private val errorResponseWriter: ErrorResponseWriter,
) : OncePerRequestFilter() {

    override fun doFilterInternal(
        request: HttpServletRequest,
        response: HttpServletResponse,
        chain: FilterChain,
    ) {
        if (request.contentLengthLong > MAX_BYTES) {
            errorResponseWriter.write(request, response, HttpStatus.CONTENT_TOO_LARGE, CommonResult.CONTENT_TOO_LARGE_FAIL)

            return
        }

        try {
            chain.doFilter(if (request.contentLengthLong < 0) CountingRequest(request) else request, response)
        } catch (e: Exception) {
            if (response.isCommitted || !isTooLarge(e)) throw e

            errorResponseWriter.write(request, response, HttpStatus.CONTENT_TOO_LARGE, CommonResult.CONTENT_TOO_LARGE_FAIL)
        }
    }

    /** 컨트롤러에 닿기 전에 본문을 읽던 필터에서 난 크기 초과인지 감싼 예외 안쪽까지 확인한다. 원인이 서로를 가리켜도 끝나게 깊이를 제한한다. */
    private fun isTooLarge(error: Exception): Boolean =
        generateSequence<Throwable>(error) { it.cause }
            .take(MAX_CAUSE_DEPTH)
            .any { it is BusinessException && it.result == CommonResult.CONTENT_TOO_LARGE_FAIL }

    /** 길이를 밝히지 않고 나눠 보낸(chunked) 본문을 읽으면서 세는 요청 */
    private class CountingRequest(
        request: HttpServletRequest,
    ) : HttpServletRequestWrapper(request) {

        private val countingStream by lazy(LazyThreadSafetyMode.NONE) { CountingStream(request.inputStream) }

        override fun getInputStream(): ServletInputStream = countingStream

        override fun getReader(): BufferedReader =
            BufferedReader(InputStreamReader(inputStream, characterEncoding ?: Charsets.UTF_8.name()))
    }

    private class CountingStream(
        private val source: ServletInputStream,
    ) : ServletInputStream() {

        private var total = 0L

        override fun read(): Int = source.read().also { if (it >= 0) count(1) }

        override fun read(
            buffer: ByteArray,
            offset: Int,
            length: Int,
        ): Int =
            source.read(buffer, offset, length).also { if (it > 0) count(it) }

        override fun isFinished(): Boolean = source.isFinished

        override fun isReady(): Boolean = source.isReady

        override fun setReadListener(listener: ReadListener) = source.setReadListener(listener)

        private fun count(bytes: Int) {
            total += bytes
            if (total > MAX_BYTES) throw BusinessException(CommonResult.CONTENT_TOO_LARGE_FAIL)
        }
    }

    companion object {

        const val ORDER = Ordered.HIGHEST_PRECEDENCE + 400
        private const val MAX_BYTES = 1024L * 1024
        private const val MAX_CAUSE_DEPTH = 10
    }
}
