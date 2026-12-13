package com.media.bus.common.logging

import jakarta.servlet.FilterChain
import jakarta.servlet.ServletException
import org.apache.logging.log4j.Level
import org.apache.logging.log4j.LogManager
import org.apache.logging.log4j.core.LogEvent
import org.apache.logging.log4j.core.Logger
import org.apache.logging.log4j.core.appender.AbstractAppender
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.ValueSource
import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.mock.web.MockHttpServletResponse
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class AccessLoggingFilterRequestTest {

    @Test
    fun `2KB에서 잘린 비밀번호는 실제 요청 로그에 남지 않고 응답은 보존된다`() {
        capture { messages, complete ->
            val request = MockHttpServletRequest("POST", "/api/v1/stop").apply {
                contentType = "application/json"
                setContent(("{\"newPassword\":\"" + "secret-fragment".repeat(300) + "\"}").toByteArray())
            }
            val response = MockHttpServletResponse()
            AccessLoggingFilter().doFilter(
                request,
                response,
                FilterChain { req, res ->
                    req.inputStream.readAllBytes()
                    (res as jakarta.servlet.http.HttpServletResponse).status = 400
                    res.contentType = "application/json"
                    res.writer.write("{\"message\":\"실패\"}")
                },
            )
            assertThat(complete.await(2, TimeUnit.SECONDS)).isTrue()
            val access = messages.single { it.startsWith("ACCESS ") }
            assertThat(access).contains("newPassword", "***").doesNotContain("secret-fragment")
            assertThat(response.contentAsString).contains("실패")
        }
    }

    @Test
    fun `아이디 찾기 본문은 기록하지 않고 경로는 한번만 계산한다`() {
        capture { messages, complete ->
            var queryReads = 0
            val request = object : MockHttpServletRequest("POST", "/api/v1/member/find/me") {
                override fun getQueryString(): String {
                    queryReads++

                    return "token=secret-token"
                }
            }.apply {
                contentType = "application/json"
                setContent("{\"memberName\":\"dummy-name\",\"phoneNumber\":\"01000000000\"}".toByteArray())
            }
            AccessLoggingFilter().doFilter(
                request,
                MockHttpServletResponse(),
                FilterChain { req, res ->
                    req.inputStream.readAllBytes()
                    (res as jakarta.servlet.http.HttpServletResponse).status = 400
                },
            )
            assertThat(complete.await(2, TimeUnit.SECONDS)).isTrue()
            assertThat(queryReads).isEqualTo(1)
            assertThat(messages.joinToString()).contains("token=***").doesNotContain("secret-token", "dummy-name", "01000000000")
        }
    }

    @Test
    fun `공개 문의 접수는 4xx여도 요청과 응답 본문을 기록하지 않는다`() {
        capture { messages, complete ->
            val request = MockHttpServletRequest("POST", "/api/v1/content/inquiry").apply {
                contentType = "application/json"
                setContent("{\"name\":\"dummy-name\",\"phone\":\"01000000000\",\"content\":\"dummy-content\"}".toByteArray())
            }
            AccessLoggingFilter().doFilter(
                request,
                MockHttpServletResponse(),
                FilterChain { req, res ->
                    req.inputStream.readAllBytes()
                    (res as jakarta.servlet.http.HttpServletResponse).status = 400
                    res.contentType = "application/json"
                    res.writer.write("{\"message\":\"dummy-name 실패\"}")
                },
            )
            assertThat(complete.await(2, TimeUnit.SECONDS)).isTrue()
            val access = messages.single { it.startsWith("ACCESS ") }
            assertThat(access).contains("-> 400").doesNotContain("dummy-name", "01000000000", "dummy-content", "req=", "res=")
        }
    }

    @Test
    fun `관리자 문의 경로는 하위 경로까지 응답 본문을 기록하지 않고 응답은 그대로 보낸다`() {
        capture { messages, complete ->
            val response = MockHttpServletResponse()
            val request = MockHttpServletRequest("GET", "/api/v1/admin/content/inquiry/0190aaaa-0000-7000-8000-000000000000")
            AccessLoggingFilter().doFilter(
                request,
                response,
                FilterChain { _, res ->
                    (res as jakarta.servlet.http.HttpServletResponse).status = 404
                    res.contentType = "application/json"
                    res.writer.write("{\"name\":\"dummy-name\",\"email\":\"dummy@example.com\"}")
                },
            )
            assertThat(complete.await(2, TimeUnit.SECONDS)).isTrue()
            assertThat(messages.joinToString()).doesNotContain("dummy-name", "dummy@example.com", "res=")
            assertThat(response.contentAsString).contains("dummy-name")
        }
    }

    @Test
    fun `문의와 이름이 비슷한 다른 경로는 기존처럼 에러 본문을 기록한다`() {
        capture { messages, complete ->
            val request = MockHttpServletRequest("GET", "/api/v1/content/inquiry-guide")
            AccessLoggingFilter().doFilter(
                request,
                MockHttpServletResponse(),
                FilterChain { _, res ->
                    (res as jakarta.servlet.http.HttpServletResponse).status = 404
                    res.contentType = "application/json"
                    res.writer.write("{\"message\":\"없음\"}")
                },
            )
            assertThat(complete.await(2, TimeUnit.SECONDS)).isTrue()
            assertThat(messages.single { it.startsWith("ACCESS ") }).contains("res=")
        }
    }

    @ParameterizedTest
    @CsvSource(
        "POST, /api/v1/auth/register",
        "POST, /api/v1/auth/login",
        "POST, /api/v1/auth/admin/login",
        "POST, /api/v1/auth/password-reset/request",
        "GET, /api/v1/member/me",
        "POST, /api/v1/member/modify",
        "POST, /api/v1/admin/members",
        "GET, /api/v1/admin/members/search",
        "GET, /api/v1/admin/admins/search",
        "GET, /api/v1/admin/users/search",
        "GET, /api/v1/admin/sales/sellers",
        "GET, /api/v1/admin/contract/member/0190aaaa-0000-7000-8000-000000000000",
        "PUT, /api/v1/admin/reservation/reservations/0190aaaa-0000-7000-8000-000000000000/status",
    )
    fun `개인정보가 오가는 경로는 실패하거나 DEBUG여도 본문과 쿼리 값을 기록하지 않는다`(method: String, path: String) {
        val failed = exchangePersonalData(method, path, status = 400, level = Level.INFO)
        val debugged = exchangePersonalData(method, path, status = 200, level = Level.DEBUG)

        assertThat(failed).hasSize(2).contains("START $method $path?keyword=***&email=***&size=***")
        assertThat(failed.last()).contains("-> 400")
        assertThat(debugged.last()).contains("-> 200")
        assertThat((failed + debugged).joinToString()).doesNotContain(*PERSONAL_DATA, "req=", "res=")
    }

    @ParameterizedTest
    @ValueSource(strings = ["홍길동", "keyword=A&홍길동", "keyword=%ED%99%8D%EA%B8%B8%EB%8F%99", "keyword=a=홍길동", "홍길동&"])
    fun `개인정보 경로의 쿼리는 형식이 어긋나도 값을 남기지 않는다`(query: String) {
        val messages = exchange(MockHttpServletRequest("GET", "/api/v1/admin/users/search").apply { queryString = query })

        assertThat(messages.joinToString()).contains("***").doesNotContain("홍길동", "%ED%99%8D")
    }

    @Test
    fun `예외가 필터 밖으로 나가면 상태 코드 대신 예외 종류를 남긴다`() {
        capture { messages, complete ->
            assertThatThrownBy {
                AccessLoggingFilter().doFilter(
                    MockHttpServletRequest("GET", "/api/v1/stop"),
                    MockHttpServletResponse(),
                    FilterChain { _, _ -> throw ServletException(IllegalStateException()) },
                )
            }.isInstanceOf(ServletException::class.java)
            assertThat(complete.await(2, TimeUnit.SECONDS)).isTrue()
            assertThat(messages.single { it.startsWith("ACCESS ") })
                .contains("-> EXCEPTION(IllegalStateException)")
                .doesNotContain("-> 200")
        }
    }

    @Test
    fun `접근 로그에 클라이언트 IP를 남긴다`() {
        val messages = exchange(MockHttpServletRequest("GET", "/api/v1/stop").apply { remoteAddr = "203.0.113.7" })

        assertThat(messages.single { it.startsWith("ACCESS ") }).contains("-> 200", "ip=203.0.113.7").doesNotContain("SLOW")
    }

    @Test
    fun `개인정보가 없는 경로의 쿼리는 그대로 기록한다`() {
        val messages = exchange(MockHttpServletRequest("GET", "/api/v1/stop").apply { queryString = "keyword=강남&size=20" })

        assertThat(messages).allMatch { it.contains("/api/v1/stop?keyword=강남&size=20") }
    }

    /** 개인정보가 든 쿼리·요청·응답을 필터에 흘려보내고 남은 로그를 돌려준다. */
    private fun exchangePersonalData(
        method: String,
        path: String,
        status: Int,
        level: Level,
    ): List<String> {
        val body = """{"memberName":"홍길동","email":"hong@example.com","phoneNumber":"01012345678","note":"상담 메모 원문"}"""
        val request = MockHttpServletRequest(method, path).apply {
            queryString = "keyword=홍길동&email=hong@example.com&size=20"
            contentType = "application/json"
            setContent(body.toByteArray())
        }

        return exchange(request, status, body, level)
    }

    private fun exchange(
        request: MockHttpServletRequest,
        status: Int = 200,
        responseBody: String = "{}",
        level: Level = Level.INFO,
    ): List<String> {
        lateinit var result: List<String>
        capture(level) { messages, complete ->
            AccessLoggingFilter().doFilter(
                request,
                MockHttpServletResponse(),
                FilterChain { req, res ->
                    req.inputStream.readAllBytes()
                    (res as jakarta.servlet.http.HttpServletResponse).status = status
                    res.contentType = "application/json"
                    res.outputStream.write(responseBody.toByteArray())
                },
            )
            assertThat(complete.await(2, TimeUnit.SECONDS)).isTrue()
            result = messages.toList()
        }

        return result
    }

    private fun capture(level: Level? = null, block: (ConcurrentLinkedQueue<String>, CountDownLatch) -> Unit) {
        val messages = ConcurrentLinkedQueue<String>()
        val complete = CountDownLatch(1)
        val appender = object : AbstractAppender("액세스로그검증", null, null, false, emptyArray()) {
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
        try { block(messages, complete) } finally { logger.level = null; logger.removeAppender(appender); appender.stop() }
    }

    private companion object {

        val PERSONAL_DATA = arrayOf("홍길동", "hong@example.com", "01012345678", "상담 메모 원문")
    }
}
