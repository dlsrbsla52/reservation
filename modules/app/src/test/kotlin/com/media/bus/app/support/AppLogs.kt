package com.media.bus.app.support

import com.media.bus.common.logging.AccessLoggingFilter
import com.media.bus.common.logging.MdcLoggingFilter
import org.apache.logging.log4j.Level
import org.apache.logging.log4j.LogManager
import org.apache.logging.log4j.core.LogEvent
import org.apache.logging.log4j.core.LoggerContext
import org.apache.logging.log4j.core.appender.AbstractAppender
import org.apache.logging.log4j.core.config.Configurator
import org.apache.logging.log4j.core.layout.PatternLayout
import org.assertj.core.api.Assertions.assertThat
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

private const val APP_LOGGER = "com.media.bus"
private const val APPENDER_NAME = "앱로그검증"
private const val DRAIN_MARKER = "앱 로그 수집 끝"

/** 앱 로거를 DEBUG로 낮춘 채 [block]을 실행하고, 그동안 남은 모든 로그를 예외 스택트레이스까지 한 문자열로 모은다. 접근 로그의 끝 줄은 응답을 보낸 뒤에 남으므로 [block]에서 시작한 요청의 끝 줄까지 기다린다 */
fun logsOf(block: () -> Unit): String {
    val lines = ConcurrentLinkedQueue<String>()
    val unfinishedRequests = ConcurrentHashMap.newKeySet<String>()
    val drained = CountDownLatch(1)
    val layout = PatternLayout.newBuilder().withPattern("%-5level %logger - %msg%n%throwable").build()
    val appender = object : AbstractAppender(APPENDER_NAME, null, layout, false, emptyArray()) {
        override fun append(event: LogEvent) {
            val message = event.message.formattedMessage

            if (message == DRAIN_MARKER) {
                drained.countDown()

                return
            }

            lines += layout.toSerializable(event)

            if (event.loggerName == AccessLoggingFilter::class.java.name) {
                val requestId = event.contextData.getValue<String>(MdcLoggingFilter.MDC_REQUEST_ID).orEmpty()

                if (message.startsWith("START ")) unfinishedRequests += requestId else unfinishedRequests -= requestId
            }
        }
    }
    val context = LogManager.getContext(false) as LoggerContext
    appender.start()
    context.configuration.rootLogger.addAppender(appender, null, null)
    Configurator.setLevel(APP_LOGGER, Level.DEBUG)

    try {
        block()
        LogManager.getLogger(APP_LOGGER).info(DRAIN_MARKER)
        assertThat(drained.await(5, TimeUnit.SECONDS)).isTrue()
        awaitState("시작한 요청의 접근 로그가 모두 남음") { unfinishedRequests.isEmpty() }
    } finally {
        context.configuration.removeLogger(APP_LOGGER)
        context.configuration.rootLogger.removeAppender(appender.name)
        context.updateLoggers()
        appender.stop()
    }

    return lines.joinToString("")
}
