package com.media.bus.common.logging

import jakarta.servlet.FilterChain
import jakarta.servlet.ServletOutputStream
import jakarta.servlet.WriteListener
import jakarta.servlet.http.HttpServletResponse
import org.apache.logging.log4j.Level
import org.apache.logging.log4j.LogManager
import org.apache.logging.log4j.core.LogEvent
import org.apache.logging.log4j.core.Logger
import org.apache.logging.log4j.core.appender.AbstractAppender
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.mock.web.MockHttpServletResponse
import java.net.ConnectException
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * ## 응답 본문을 쓰다 실패한 요청의 접근 로그
 *
 * Spring Session은 본문이 다 써지는 순간 세션을 저장한다. 이때 저장소 장애가 나면 바깥 필터가 503으로 바꾸므로,
 * 처리가 200으로 끝났더라도 접근 로그에 200이 남으면 안 된다.
 */
@DisplayName("AccessLoggingFilter — 응답 쓰기 실패")
class AccessLoggingFilterResponseFailureSpecTest {

    /** 본문을 실제로 쓰는 순간 정해 둔 예외를 던지는 응답. */
    private class FailingResponse(
        private val failure: RuntimeException,
    ) : MockHttpServletResponse() {

        override fun getOutputStream(): ServletOutputStream = object : ServletOutputStream() {
            override fun isReady(): Boolean = true

            override fun setWriteListener(listener: WriteListener?) = Unit

            override fun write(value: Int): Unit = throw failure
        }
    }

    @Test
    fun `본문을 쓰다 예외가 나면 200 대신 가장 안쪽 예외 이름이 남고 예외는 밖으로 나간다`() {
        val failure = IllegalStateException(ConnectException("dummy"))

        val messages = capture {
            assertThatThrownBy { exchange(FailingResponse(failure), status = 200) }.isSameAs(failure)
        }

        assertThat(messages.single { it.startsWith("ACCESS ") })
            .contains("-> EXCEPTION(ConnectException)")
            .doesNotContain("-> 200")
    }

    @Test
    fun `정상 응답은 본문이 그대로 전달되고 200 한 줄만 남는다`() {
        val response = MockHttpServletResponse()

        val messages = capture { exchange(response, status = 200) }

        assertThat(response.status).isEqualTo(200)
        assertThat(response.contentAsByteArray).isEqualTo(RESPONSE_BODY.toByteArray())
        assertThat(messages.single { it.startsWith("ACCESS ") })
            .contains("ACCESS POST /api/v1/stop -> 200")
            .doesNotContain("req=", "res=")
    }

    @Test
    fun `4xx 응답은 본문이 그대로 전달되고 요청과 응답 본문이 로그에 남는다`() {
        val response = MockHttpServletResponse()

        val messages = capture { exchange(response, status = 400) }

        assertThat(response.status).isEqualTo(400)
        assertThat(response.contentAsByteArray).isEqualTo(RESPONSE_BODY.toByteArray())
        assertThat(messages.single { it.startsWith("ACCESS ") })
            .contains("-> 400", "req=$REQUEST_BODY", "res=$RESPONSE_BODY")
    }

    @Test
    fun `처리 중 난 예외와 본문을 쓰다 난 예외가 함께 있으면 처리 중 난 예외가 밖으로 나간다`() {
        val handlingFailure = IllegalArgumentException("dummy")
        val writingFailure = IllegalStateException(ConnectException("dummy"))

        val messages = capture {
            assertThatThrownBy { exchange(FailingResponse(writingFailure), status = 200, failure = handlingFailure) }
                .isSameAs(handlingFailure)
        }

        assertThat(messages.single { it.startsWith("ACCESS ") }).contains("-> EXCEPTION(").doesNotContain("-> 200")
    }

    /** 본문을 쓴 뒤 [failure]가 있으면 던지는 처리를 필터에 태운다. */
    private fun exchange(
        response: HttpServletResponse,
        status: Int,
        failure: RuntimeException? = null,
    ) {
        val request = MockHttpServletRequest("POST", "/api/v1/stop").apply {
            contentType = "application/json"
            setContent(REQUEST_BODY.toByteArray())
        }
        val chain = FilterChain { req, res ->
            req.inputStream.readAllBytes()
            (res as HttpServletResponse).status = status
            res.contentType = "application/json"
            res.outputStream.write(RESPONSE_BODY.toByteArray())
            failure?.let { throw it }
        }

        AccessLoggingFilter().doFilter(request, response, chain)
    }

    private fun capture(block: () -> Unit): List<String> {
        val messages = ConcurrentLinkedQueue<String>()
        val complete = CountDownLatch(1)
        val appender = object : AbstractAppender("응답실패액세스로그검증", null, null, false, emptyArray()) {
            override fun append(event: LogEvent) {
                val message = event.message.formattedMessage
                messages.add(message)
                if (message.startsWith("ACCESS ")) complete.countDown()
            }
        }
        val logger = LogManager.getLogger(AccessLoggingFilter::class.java) as Logger
        appender.start()
        logger.addAppender(appender)
        logger.level = Level.INFO

        try {
            block()
            assertThat(complete.await(2, TimeUnit.SECONDS)).isTrue()
        } finally {
            logger.level = null
            logger.removeAppender(appender)
            appender.stop()
        }

        return messages.toList()
    }

    private companion object {

        const val REQUEST_BODY = """{"stopName":"요청정류장"}"""
        const val RESPONSE_BODY = """{"message":"응답본문"}"""
    }
}
