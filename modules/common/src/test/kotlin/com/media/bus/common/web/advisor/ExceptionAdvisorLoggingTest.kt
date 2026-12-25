package com.media.bus.common.web.advisor

import com.media.bus.common.exceptions.NoAuthenticationException
import com.media.bus.common.exceptions.NoAuthorizationException
import com.media.bus.common.result.type.CommonResult
import org.apache.logging.log4j.Level
import org.apache.logging.log4j.LogManager
import org.apache.logging.log4j.core.LogEvent
import org.apache.logging.log4j.core.Logger
import org.apache.logging.log4j.core.appender.AbstractAppender
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.springframework.security.access.AccessDeniedException
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.*
import org.springframework.test.web.servlet.setup.MockMvcBuilders
import org.springframework.web.bind.annotation.*

/**
 * ## 예외 처리기가 남기는 로그
 *
 * 로그인 실패마다 ERROR 스택트레이스를 남기면, 비밀번호 대입 공격만으로 로그 보관 용량이 밀려 다른 기록이 사라진다.
 * 권한 없는 요청(403)도 클라이언트가 반복할 수 있으므로 같은 기준을 적용한다.
 * 잘못 입력한 값은 개인정보일 수 있으므로 로그에는 필드 이름만 남긴다.
 */
@DisplayName("ExceptionAdvisor — 로그")
class ExceptionAdvisorLoggingTest {

    @RestController
    class ProbeController {

        @PostMapping("/probe/login")
        fun login(): String = throw NoAuthenticationException(CommonResult.BAD_CREDENTIAL_FAIL)

        @GetMapping("/probe/forbidden")
        fun forbidden(): String = throw NoAuthorizationException()

        @GetMapping("/probe/denied")
        fun denied(): String = throw AccessDeniedException("dummy")

        @GetMapping("/probe/search")
        fun search(@RequestParam("page") page: Int): String = page.toString()
    }

    private class Entry(
        val level: Level,
        val message: String,
        val thrown: Throwable?,
    )

    private val mockMvc = MockMvcBuilders.standaloneSetup(ProbeController())
        .setControllerAdvice(ExceptionAdvisor())
        .build()

    @Test
    fun `인증 실패는 스택트레이스 없이 결과 코드만 WARN으로 남는다`() {
        val entries = capture {
            mockMvc.perform(post("/probe/login"))
                .andExpect(status().isUnauthorized)
                .andExpect(jsonPath("$.code").value(CommonResult.BAD_CREDENTIAL_FAIL.code))
        }

        assertThat(entries).hasSize(1)
        assertThat(entries.single().level).isEqualTo(Level.WARN)
        assertThat(entries.single().thrown).isNull()
        assertThat(entries.single().message).contains("POST /probe/login", CommonResult.BAD_CREDENTIAL_FAIL.code)
    }

    @Test
    fun `권한 없음은 스택트레이스 없이 WARN으로 남는다`() {
        listOf("/probe/forbidden", "/probe/denied").forEach { path ->
            val entries = capture { mockMvc.perform(get(path)).andExpect(status().isForbidden) }

            assertThat(entries).hasSize(1)
            assertThat(entries.single().level).isEqualTo(Level.WARN)
            assertThat(entries.single().thrown).isNull()
            assertThat(entries.single().message).contains("GET $path")
        }
    }

    @Test
    fun `형식이 틀린 파라미터는 응답에만 값을 주고 로그에는 이름만 남긴다`() {
        val entries = capture {
            mockMvc.perform(get("/probe/search").param("page", "dummy-phone"))
                .andExpect(status().isBadRequest)
                .andExpect(jsonPath("$.code").value("00260"))
                .andExpect(jsonPath("$.errors[0].message").value("허용되지 않는 값입니다: dummy-phone"))
        }

        assertThat(entries.single().message).contains("page").doesNotContain("dummy-phone")
    }

    private fun capture(block: () -> Unit): List<Entry> {
        val entries = mutableListOf<Entry>()
        val appender = object : AbstractAppender("예외로그검증", null, null, false, emptyArray()) {
            override fun append(event: LogEvent) {
                entries += Entry(event.level, event.message.formattedMessage, event.thrown)
            }
        }
        val logger = LogManager.getLogger(ExceptionAdvisor::class.java) as Logger
        appender.start()
        logger.addAppender(appender)
        try { block() } finally { logger.removeAppender(appender); appender.stop() }

        return entries
    }
}
