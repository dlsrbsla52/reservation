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
 * ## 파트너·등급표·노선정류소 요청의 접근 로그
 *
 * 파트너 신청에는 광고주 이름과 메모가, 등급표와 노선정류소 파일에는 공개하지 않는 정류장 목록이 들어 있다.
 * 요청이 실패하거나 DEBUG를 켜도 본문과 쿼리 값이 로그에 남지 않는지 확인한다.
 */
@DisplayName("AccessLoggingFilter 파트너 부킹 경로")
class AccessLoggingFilterPartnerSpecTest {

    @ParameterizedTest
    @CsvSource(
        "GET, /api/v1/partner/stops",
        "GET, /api/v1/partner/booking-board",
        "POST, /api/v1/partner/bookings",
        "DELETE, /api/v1/partner/bookings/0190aaaa-0000-7000-8000-000000000000",
        "GET, /api/v1/admin/stop/grade-tables",
        "POST, /api/v1/admin/stop/grade-tables",
        "POST, /api/v1/admin/stop/grade-tables/0190aaaa-0000-7000-8000-000000000000/stops",
        "GET, /api/v1/admin/stop/grade-tables/0190aaaa-0000-7000-8000-000000000000/report",
        "POST, /api/v1/admin/stop/route-file/stops",
    )
    fun `요청이 실패하거나 DEBUG여도 본문과 쿼리 값을 남기지 않는다`(method: String, path: String) {
        val failed = exchange(method, path, status = 400, level = Level.INFO)
        val debugged = exchange(method, path, status = 200, level = Level.DEBUG)

        assertThat(failed).hasSize(2).contains("START $method $path?keyword=***&size=***")
        assertThat(failed.last()).contains("-> 400")
        assertThat(debugged.last()).contains("-> 200")
        assertThat((failed + debugged).joinToString()).doesNotContain("테스트광고주", "테스트메모", "테스트정류장", "req=", "res=")
    }

    /** 내용이 든 쿼리·요청·응답을 필터에 흘려보내고 남은 로그를 돌려준다. */
    private fun exchange(
        method: String,
        path: String,
        status: Int,
        level: Level,
    ): List<String> {
        val body = """{"advertiserName":"테스트광고주","memo":"테스트메모","stopName":"테스트정류장"}""".toByteArray()
        val request = MockHttpServletRequest(method, path).apply {
            queryString = "keyword=테스트광고주&size=20"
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
        val appender = object : AbstractAppender("파트너액세스로그검증", null, null, false, emptyArray()) {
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
