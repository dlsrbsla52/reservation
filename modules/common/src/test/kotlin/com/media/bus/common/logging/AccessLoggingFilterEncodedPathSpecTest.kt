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
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.mock.web.MockHttpServletResponse
import java.net.URLDecoder
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * ## 인코딩한 개인정보 경로의 접근 로그
 *
 * 서블릿 컨테이너는 `%61uth`를 `auth`로 풀어 같은 컨트롤러로 보낸다.
 * 가림 판정도 풀어 낸 경로로 해야 인코딩한 요청의 개인정보가 로그에 남지 않는다.
 */
@DisplayName("AccessLoggingFilter — 인코딩한 개인정보 경로")
class AccessLoggingFilterEncodedPathSpecTest {

    @Test
    fun `인코딩한 로그인 경로도 4xx에서 본문이 남지 않고 경로는 원문으로 찍힌다`() {
        val messages = exchange("POST", "/api/v1/%61uth/login")

        assertThat(messages).anyMatch { it.startsWith("START POST /api/v1/%61uth/login") }
        assertThat(messages.single { it.startsWith("ACCESS ") }).contains("ACCESS POST /api/v1/%61uth/login -> 400")
        assertThat(messages.joinToString()).doesNotContain("테스트회원", "req=", "res=")
    }

    @Test
    fun `인코딩한 회원 검색 경로도 쿼리 값을 가리고 경로는 원문으로 찍힌다`() {
        val messages = exchange("GET", "/api/v1/admin/%75sers/search", query = "keyword=테스트회원&size=20")

        assertThat(messages.single { it.startsWith("ACCESS ") })
            .contains("ACCESS GET /api/v1/admin/%75sers/search?keyword=***&size=*** -> 400")
        assertThat(messages.joinToString()).doesNotContain("테스트회원", "req=", "res=")
    }

    @ParameterizedTest
    @ValueSource(strings = ["/api/v1/authx", "/api/v1/%61uthx"])
    fun `비슷하지만 다른 경로는 4xx 본문과 쿼리 값을 그대로 남긴다`(path: String) {
        val messages = exchange("POST", path, query = "keyword=테스트회원")

        assertThat(messages.single { it.startsWith("ACCESS ") })
            .contains("ACCESS POST $path?keyword=테스트회원 -> 400", "req=", "res=")
    }

    @ParameterizedTest
    @ValueSource(strings = ["/api/v1/auth", "/api/v1/auth/login", "/api/v1/member/me", "/api/v1/admin/users/search"])
    fun `개인정보 경로와 그 하위 경로는 개인정보 경로로 판정한다`(path: String) {
        assertThat(AccessLoggingFilter.isPersonalDataPath(path)).isTrue()
    }

    @ParameterizedTest
    @ValueSource(strings = ["/api/v1/authx", "/api/v1/stop", "/api/v1/content/inquiry-guide", "/api/v1", "/"])
    fun `비슷하거나 관련 없는 경로는 개인정보 경로가 아니다`(path: String) {
        assertThat(AccessLoggingFilter.isPersonalDataPath(path)).isFalse()
    }

    /** 이름이 든 요청·응답을 400으로 끝내고 남은 로그를 돌려준다. 컨테이너처럼 servletPath에는 풀어 낸 경로를 둔다. */
    private fun exchange(
        method: String,
        path: String,
        query: String? = null,
    ): List<String> {
        val body = """{"memberName":"테스트회원"}""".toByteArray()
        val request = MockHttpServletRequest(method, path).apply {
            servletPath = URLDecoder.decode(path, Charsets.UTF_8)
            queryString = query
            contentType = "application/json"
            setContent(body)
        }
        val chain = FilterChain { req, res ->
            req.inputStream.readAllBytes()
            (res as HttpServletResponse).status = 400
            res.contentType = "application/json"
            res.outputStream.write(body)
        }

        return capture { AccessLoggingFilter().doFilter(request, MockHttpServletResponse(), chain) }
    }

    private fun capture(block: () -> Unit): List<String> {
        val messages = ConcurrentLinkedQueue<String>()
        val complete = CountDownLatch(1)
        val appender = object : AbstractAppender("인코딩경로액세스로그검증", null, null, false, emptyArray()) {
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
}
