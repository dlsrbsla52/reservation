package com.media.bus.common.test

import org.apache.logging.log4j.Level
import org.apache.logging.log4j.LogManager
import org.apache.logging.log4j.MarkerManager
import org.apache.logging.log4j.core.LogEvent
import org.apache.logging.log4j.core.Logger
import org.apache.logging.log4j.core.appender.AbstractAppender
import org.apache.logging.log4j.core.config.AbstractConfiguration
import org.junit.jupiter.api.Assertions.assertTrue
import java.util.UUID
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.reflect.KClass

/** 모은 로그 한 줄. */
data class CapturedLog(
    val level: Level,
    val message: String,
    val thrown: Throwable?,
)

/**
 * ## 테스트에서 클래스 하나가 남긴 로그를 모은다
 *
 * ```
 * val logs = LogCapture.of(AccessLoggingFilter::class) { filter.doFilter(request, response, chain) }
 * ```
 *
 * 비동기 로거는 다른 스레드가 순서대로 로그를 쓴다. 그래서 블록이 끝난 뒤 같은 로거로 끝 표시를 보내고
 * 그 표시가 올 때까지 기다려, 앞서 남긴 로그가 빠지지 않게 한다. 끝 표시는 결과에 넣지 않지만 콘솔에는 한 줄 보인다.
 *
 * 블록이 따로 띄운 스레드의 로그는 그 스레드가 블록 안에서 끝나야 모인다.
 */
class LogCapture private constructor(
    private val logger: Logger,
) {

    private val captured = ConcurrentLinkedQueue<CapturedLog>()
    private val drained = CountDownLatch(1)

    private val appender = object : AbstractAppender("LogCapture-${UUID.randomUUID()}", null, null, false, emptyArray()) {
        override fun append(event: LogEvent) {
            // 비동기 로거는 이벤트 객체를 다시 쓰므로 여기서 값을 꺼내 둔다.
            if (event.marker == END) drained.countDown()
            else captured.add(CapturedLog(event.level, event.message.formattedMessage, event.thrown))
        }
    }

    private fun run(level: Level?, block: () -> Unit): List<CapturedLog> {
        val previousLevel = logger.level
        appender.start()
        logger.addAppender(appender)
        // appender를 붙이면 로거 설정이 다시 만들어지므로 수준은 그 뒤에 정한다.
        logger.level = level ?: previousLevel

        try {
            block()
            // OFF로 남긴 로그는 로거 수준과 상관없이 나간다.
            logger.log(Level.OFF, END, "LogCapture 끝")
            assertTrue(drained.await(DRAIN_TIMEOUT_SECONDS, TimeUnit.SECONDS), "로그가 제한 시간 안에 모이지 않았다")
        } finally {
            logger.level = previousLevel
            (logger.context.configuration as AbstractConfiguration).removeAppender(appender.name)
        }

        return captured.toList()
    }

    companion object {

        private const val DRAIN_TIMEOUT_SECONDS = 5L
        private val END = MarkerManager.getMarker("LOG_CAPTURE_END")

        /** [block]을 실행하는 동안 [type]의 로거가 남긴 로그를 순서대로 돌려준다. [level]을 주면 그동안만 그 수준으로 바꾼다. */
        fun of(
            type: KClass<*>,
            level: Level? = null,
            block: () -> Unit,
        ): List<CapturedLog> = LogCapture(LogManager.getLogger(type.java) as Logger).run(level, block)
    }
}
