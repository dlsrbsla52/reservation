package com.media.bus.common.web.advisor

import com.media.bus.common.exceptions.BaseException
import com.media.bus.common.exceptions.BusinessException
import com.media.bus.common.exceptions.NoAuthenticationException
import com.media.bus.common.exceptions.NoAuthorizationException
import com.media.bus.common.exceptions.ServiceException
import com.media.bus.common.result.Result
import com.media.bus.common.result.type.CommonResult
import io.github.resilience4j.bulkhead.Bulkhead
import io.github.resilience4j.bulkhead.BulkheadFullException
import io.mockk.mockk
import jakarta.validation.Valid
import jakarta.validation.constraints.NotBlank
import org.apache.logging.log4j.Level
import org.apache.logging.log4j.LogManager
import org.apache.logging.log4j.core.LogEvent
import org.apache.logging.log4j.core.Logger
import org.apache.logging.log4j.core.appender.AbstractAppender
import org.assertj.core.api.Assertions.assertThat
import org.jetbrains.exposed.v1.core.Transaction
import org.jetbrains.exposed.v1.exceptions.ExposedSQLException
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.http.converter.json.JacksonJsonHttpMessageConverter
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.ResultActions
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.*
import org.springframework.test.web.servlet.setup.MockMvcBuilders
import org.springframework.transaction.TransactionSystemException
import org.springframework.web.bind.annotation.*
import org.springframework.web.server.ResponseStatusException
import java.sql.SQLException
import java.sql.SQLTransientConnectionException

/**
 * ## 예외별 HTTP 상태·결과 코드·로그 수준
 *
 * 컨트롤러에서 난 예외가 어떤 응답이 되고 로그에 어떻게 남는지 확인한다.
 * 응답 변환기는 JSON 하나만 두어, 맞출 수 없는 `Accept`가 실제로 Spring의 406 예외가 되게 한다.
 */
@DisplayName("ExceptionAdvisor — 상태와 결과 코드")
class ExceptionAdvisorStatusSpecTest {

    class Payload(
        val name: String,
    )

    class ValidatedBody {

        @field:NotBlank
        var name: String? = null
    }

    @RestController
    class ProbeController {

        @GetMapping("/probe/payload")
        fun payload(): Payload = Payload("dummy")

        @GetMapping("/probe/header")
        fun header(@RequestHeader("X-Probe") value: String): Payload = Payload(value)

        @PostMapping("/probe/validated")
        fun validated(@Valid @RequestBody body: ValidatedBody): Payload = Payload(body.name.orEmpty())
    }

    /** 요청을 받으면 정해 둔 예외를 던진다. */
    @RestController
    class FailingController(
        private val failure: Exception,
    ) {

        @GetMapping("/probe/failure")
        fun fail(): Payload = throw failure
    }

    /** 이 모듈의 결과 코드와 상관없이 상태를 선언하는 다른 모듈의 결과 코드 역할. */
    enum class ProbeResult(
        override val code: String,
        override val message: String,
        private val status: HttpStatus,
    ) : Result {

        RATE_LIMITED("T0001", "호출 제한", HttpStatus.TOO_MANY_REQUESTS),
        CONFLICTED("T0002", "충돌", HttpStatus.CONFLICT),
        ;

        override fun httpStatus(): HttpStatus = status
    }

    private class Entry(
        val level: Level,
        val message: String,
        val thrown: Throwable?,
    )

    private val mockMvc = mockMvcOf(ProbeController())

    // ---- 저장소 장애 ----

    @Test
    fun `연결 실패를 원인으로 둔 ExposedSQLException은 503이다`() {
        assertResponse(performFailure(exposedFailure(SQLTransientConnectionException("dummy"))), HttpStatus.SERVICE_UNAVAILABLE, "00290")
    }

    @Test
    fun `연결이 끊겨 커밋이 실패한 TransactionSystemException은 503이다`() {
        val failure = TransactionSystemException("dummy", SQLException("dummy", "08006"))

        assertResponse(performFailure(failure), HttpStatus.SERVICE_UNAVAILABLE, "00290")
    }

    @ParameterizedTest
    @ValueSource(strings = ["23505", "23502", "42601"])
    fun `제약 위반이나 문법 오류인 SQLException은 500이다`(sqlState: String) {
        val failure = SQLException("dummy", sqlState)

        assertResponse(performFailure(failure), HttpStatus.INTERNAL_SERVER_ERROR, "00100")
        assertResponse(performFailure(exposedFailure(failure)), HttpStatus.INTERNAL_SERVER_ERROR, "00100")
    }

    // ---- 예외가 갖는 상태와 응답 ----

    @Test
    fun `예외가 종류에 맞는 HTTP 상태를 갖는다`() {
        val statuses = listOf<BaseException>(
            BusinessException(ProbeResult.CONFLICTED),
            BusinessException(CommonResult.VALIDATION_FAIL),
            NoAuthenticationException(ProbeResult.CONFLICTED),
            NoAuthorizationException(ProbeResult.CONFLICTED),
            ServiceException(ProbeResult.CONFLICTED),
        ).map { it.httpStatus }

        assertThat(statuses).containsExactly(
            HttpStatus.CONFLICT,
            HttpStatus.BAD_REQUEST,
            HttpStatus.UNAUTHORIZED,
            HttpStatus.FORBIDDEN,
            HttpStatus.INTERNAL_SERVER_ERROR,
        )
    }

    @Test
    fun `예외별 응답은 예외의 상태와 결과 코드를 쓴다`() {
        assertResponse(performFailure(BusinessException(ProbeResult.CONFLICTED)), HttpStatus.CONFLICT, "T0002")
        assertResponse(performFailure(BusinessException(CommonResult.USER_NOT_FOUND_FAIL)), HttpStatus.NOT_FOUND, "00256")
        assertResponse(performFailure(NoAuthenticationException(CommonResult.BAD_CREDENTIAL_FAIL)), HttpStatus.UNAUTHORIZED, "00221")
        assertResponse(performFailure(NoAuthorizationException(CommonResult.AUTHORIZATION_FAIL)), HttpStatus.FORBIDDEN, "00230")
        assertResponse(performFailure(ServiceException(ProbeResult.CONFLICTED)), HttpStatus.INTERNAL_SERVER_ERROR, "T0002")
    }

    @Test
    fun `본문 검증 실패는 400이고 틀린 필드를 알려 준다`() {
        val result = mockMvc.perform(post("/probe/validated").contentType(MediaType.APPLICATION_JSON).content("""{"name":""}"""))

        assertResponse(result, HttpStatus.BAD_REQUEST, "00260")
        result.andExpect(jsonPath("$.errors.length()").value(1))
            .andExpect(jsonPath("$.errors[0].field").value("name"))
    }

    @Test
    fun `4xx 예외는 스택트레이스 없이 결과 코드가 든 WARN 한 줄로 남는다`() {
        val failures = listOf<BaseException>(
            BusinessException(ProbeResult.CONFLICTED),
            BusinessException(CommonResult.BULKHEAD_FULL),
            NoAuthenticationException(CommonResult.BAD_CREDENTIAL_FAIL),
            NoAuthorizationException(CommonResult.AUTHORIZATION_FAIL),
        )

        failures.forEach { failure ->
            val entry = capture { performFailure(failure) }.single()

            assertThat(entry.level).isEqualTo(Level.WARN)
            assertThat(entry.thrown).isNull()
            assertThat(entry.message).contains(failure.result.code)
        }
    }

    @Test
    fun `5xx 예외는 예외 객체가 붙은 ERROR로 남는다`() {
        val failures = listOf(
            ServiceException(ProbeResult.CONFLICTED),
            BusinessException(CommonResult.SERVICE_UNAVAILABLE_FAIL),
        )

        failures.forEach { failure ->
            val entry = capture { performFailure(failure) }.single()

            assertThat(entry.level).isEqualTo(Level.ERROR)
            assertThat(entry.thrown).isSameAs(failure)
        }
    }

    // ---- 동시 요청 초과(429) ----

    @Test
    fun `동시 요청 초과는 직접 난 것과 업무 예외로 바뀐 것 모두 429이고 Retry-After가 붙는다`() {
        val failures = listOf(
            BulkheadFullException.createBulkheadFullException(Bulkhead.ofDefaults("probe")),
            BusinessException(CommonResult.BULKHEAD_FULL),
        )

        failures.forEach { failure ->
            val result = performFailure(failure)

            assertResponse(result, HttpStatus.TOO_MANY_REQUESTS, "00270")
            result.andExpect(header().string(HttpHeaders.RETRY_AFTER, "1"))
        }
    }

    @Test
    fun `429를 선언한 다른 결과 코드에는 Retry-After가 붙지 않는다`() {
        val result = performFailure(BusinessException(ProbeResult.RATE_LIMITED))

        assertResponse(result, HttpStatus.TOO_MANY_REQUESTS, "T0001")
        result.andExpect(header().doesNotExist(HttpHeaders.RETRY_AFTER))
    }

    // ---- 요청 형식 오류 ----

    @Test
    fun `JSON만 만드는 API를 XML로 요청하면 406이고 본문은 JSON이다`() {
        val entries = capture {
            val result = mockMvc.perform(get("/probe/payload").accept(MediaType.APPLICATION_XML))

            assertResponse(result, HttpStatus.NOT_ACCEPTABLE, "00284")
            result.andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
        }

        assertThat(entries.single().level).isEqualTo(Level.WARN)
        assertThat(entries.single().thrown).isNull()
    }

    @Test
    fun `필수 헤더가 없으면 400이다`() {
        assertResponse(mockMvc.perform(get("/probe/header")), HttpStatus.BAD_REQUEST, "00260")
    }

    @Test
    fun `전용 처리기가 없는 Spring의 4xx 예외는 그 상태로 응답한다`() {
        assertResponse(performFailure(ResponseStatusException(HttpStatus.GONE)), HttpStatus.GONE, "00285")
        assertResponse(performFailure(ResponseStatusException(HttpStatus.BAD_REQUEST)), HttpStatus.BAD_REQUEST, "00260")
    }

    @Test
    fun `Spring의 5xx 예외는 500이다`() {
        val failure = ResponseStatusException(HttpStatus.BAD_GATEWAY)

        assertResponse(performFailure(failure), HttpStatus.INTERNAL_SERVER_ERROR, "00100")
    }

    private fun performFailure(failure: Exception): ResultActions =
        mockMvcOf(FailingController(failure)).perform(get("/probe/failure"))

    private fun assertResponse(
        result: ResultActions,
        status: HttpStatus,
        code: String,
    ) {
        result.andExpect(status().`is`(status.value()))
            .andExpect(jsonPath("$.status").value(status.value()))
            .andExpect(jsonPath("$.code").value(code))
    }

    private fun mockMvcOf(controller: Any): MockMvc = MockMvcBuilders.standaloneSetup(controller)
        .setControllerAdvice(ExceptionAdvisor())
        .setMessageConverters(JacksonJsonHttpMessageConverter())
        .build()

    private fun exposedFailure(cause: SQLException): ExposedSQLException =
        ExposedSQLException(cause, emptyList(), mockk<Transaction>())

    private fun capture(block: () -> Unit): List<Entry> {
        val entries = mutableListOf<Entry>()
        val appender = object : AbstractAppender("예외상태로그검증", null, null, false, emptyArray()) {
            override fun append(event: LogEvent) {
                entries += Entry(event.level, event.message.formattedMessage, event.thrown)
            }
        }
        val logger = LogManager.getLogger(ExceptionAdvisor::class.java) as Logger
        appender.start()
        logger.addAppender(appender)

        try {
            block()
        } finally {
            logger.removeAppender(appender)
            appender.stop()
        }

        return entries
    }
}
