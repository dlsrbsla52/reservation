package com.media.bus.common.logging

import jakarta.servlet.FilterChain
import jakarta.servlet.http.HttpServletResponse
import org.apache.logging.log4j.Level
import org.apache.logging.log4j.LogManager
import org.apache.logging.log4j.core.LogEvent
import org.apache.logging.log4j.core.Logger
import org.apache.logging.log4j.core.appender.AbstractAppender
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.mock.web.MockHttpServletResponse
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * ## 기존 판매분 요청의 접근 로그
 *
 * 판매분 미리보기·넣기 요청에는 공개하지 않는 판매 목록(정류장 코드·이름·종료일)이 들어 있다.
 * 요청이 실패하거나 DEBUG를 켜도 본문과 쿼리 값이 로그에 남지 않는지 확인한다.
 */
@DisplayName("AccessLoggingFilter 기존 판매분 경로")
class AccessLoggingFilterExistingSaleSpecTest {

    @ParameterizedTest
    @CsvSource(
        "POST, /api/v1/admin/contract/existing-sales/preview",
        "POST, /api/v1/admin/contract/existing-sales",
    )
    fun `요청이 실패하거나 DEBUG여도 본문과 쿼리 값을 남기지 않는다`(method: String, path: String) {
        val failed = exchange(method, path, status = 400, level = Level.INFO)
        val debugged = exchange(method, path, status = 200, level = Level.DEBUG)

        assertThat(failed).hasSize(2).contains("START $method $path?keyword=***&size=***")
        assertThat(failed.last()).contains("-> 400")
        assertThat(debugged.last()).contains("-> 200")
        assertThat((failed + debugged).joinToString()).doesNotContain("테스트정류장", "90001", "2099-12-31", "req=", "res=")
    }

    /** 판매 목록이 든 쿼리·요청·응답을 필터에 흘려보내고 남은 로그를 돌려준다. */
    private fun exchange(
        method: String,
        path: String,
        status: Int,
        level: Level,
    ): List<String> {
        val body = """{"rows":[{"arsNo":"90001","stopName":"테스트정류장","endDate":"2099-12-31"}]}""".toByteArray()
        val request = MockHttpServletRequest(method, path).apply {
            queryString = "keyword=테스트정류장&size=20"
            contentType = "application/json"
            setContent(body)
        }
        val chain = FilterChain { req, res ->
            req.inputStream.readAllBytes()
            (res as HttpServletResponse).status = status
            res.contentType = "application/json"
            res.outputStream.write(body)
        }

        return capture(level) { AccessLoggingFilter().doFilter(request, MockHttpServletResponse(), chain) }
    }

    private fun capture(level: Level, block: () -> Unit): List<String> {
        val messages = ConcurrentLinkedQueue<String>()
        val complete = CountDownLatch(1)
        val appender = object : AbstractAppender("기존판매분액세스로그검증", null, null, false, emptyArray()) {
            override fun append(event: LogEvent) {
                val message = event.message.formattedMessage
                messages.add(message)
                if (message.startsWith("ACCESS ")) complete.countDown()
            }
        }
        val logger = LogManager.getLogger(AccessLoggingFilter::class.java) as Logger
        appender.start()
        logger.addAppender(appender)
        logger.level = level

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
}
