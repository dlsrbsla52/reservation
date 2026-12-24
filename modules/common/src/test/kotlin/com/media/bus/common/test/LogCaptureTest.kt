package com.media.bus.common.test

import org.apache.logging.log4j.Level
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.slf4j.LoggerFactory

@DisplayName("LogCapture — 로그 모으기")
class LogCaptureTest {

    private val log = LoggerFactory.getLogger(LogCaptureTest::class.java)

    @Test
    fun `블록에서 남긴 로그를 빠짐없이 순서대로 모은다`() {
        val logs = LogCapture.of(LogCaptureTest::class) { repeat(500) { log.info("줄 {}", it) } }

        assertThat(logs.map { it.message }).isEqualTo(List(500) { "줄 $it" })
    }

    @Test
    fun `수준과 예외 객체를 함께 돌려준다`() {
        val failure = IllegalStateException()

        val logs = LogCapture.of(LogCaptureTest::class) { log.error("실패", failure) }

        assertThat(logs).containsExactly(CapturedLog(Level.ERROR, "실패", failure))
    }

    @Test
    fun `지정한 수준은 블록 안에서만 적용된다`() {
        val debugBefore = log.isDebugEnabled

        val lowered = LogCapture.of(LogCaptureTest::class, Level.DEBUG) { log.debug("자세히") }
        val raised = LogCapture.of(LogCaptureTest::class, Level.ERROR) { log.warn("경고") }

        assertThat(lowered.map { it.message }).containsExactly("자세히")
        assertThat(raised).isEmpty()
        assertThat(log.isDebugEnabled).isEqualTo(debugBefore)
    }

    @Test
    fun `블록에서 난 예외는 그대로 나가고 다음 모으기에 영향을 주지 않는다`() {
        assertThatThrownBy {
            LogCapture.of(LogCaptureTest::class) {
                log.info("예외 전")

                throw IllegalArgumentException()
            }
        }.isInstanceOf(IllegalArgumentException::class.java)

        assertThat(LogCapture.of(LogCaptureTest::class) { log.info("다음") }.map { it.message }).containsExactly("다음")
    }
}
