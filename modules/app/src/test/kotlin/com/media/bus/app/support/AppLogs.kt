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
private const val WAIT_SECONDS = 5L
private const val POLL_MILLIS = 10L

/** 앱 로거를 DEBUG로 낮춘 채 [block]을 실행하고, 그동안 남은 모든 로그를 예외 스택트레이스까지 한 문자열로 모은다. 서버는 응답을 보낸 뒤 ACCESS 줄을 쓰므로 받은 요청의 ACCESS 줄까지 기다린다 */
fun logsOf(block: () -> Unit): String {
    val lines = ConcurrentLinkedQueue<String>()
    val drained = CountDownLatch(1)
    val unfinishedRequests = ConcurrentHashMap.newKeySet<String>()
    val layout = PatternLayout.newBuilder().withPattern("%-5level %logger - %msg%n%throwable").build()
    val appender = object : AbstractAppender(APPENDER_NAME, null, layout, false, emptyArray()) {
        override fun append(event: LogEvent) {
            if (event.message.formattedMessage == DRAIN_MARKER) {
                drained.countDown()
            } else {
                lines += layout.toSerializable(event)
                trackRequest(event, unfinishedRequests)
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
        assertThat(drained.await(WAIT_SECONDS, TimeUnit.SECONDS)).isTrue()
        awaitEmpty(unfinishedRequests)
    } finally {
        context.configuration.removeLogger(APP_LOGGER)
        context.configuration.rootLogger.removeAppender(appender.name)
        context.updateLoggers()
        appender.stop()
    }

    return lines.joinToString("")
}

/** 접근 로그의 START에서 요청 ID를 넣고 같은 요청의 ACCESS에서 뺀다 */
private fun trackRequest(event: LogEvent, unfinished: MutableSet<String>) {
    if (event.loggerName != AccessLoggingFilter::class.java.name) return

    val requestId = event.contextData.getValue<String>(MdcLoggingFilter.MDC_REQUEST_ID) ?: return
    val message = event.message.formattedMessage

    if (message.startsWith("START ")) unfinished += requestId
    if (message.startsWith("ACCESS ")) unfinished -= requestId
}

/** ACCESS 줄이 오지 않은 요청이 없어질 때까지 기다린다. 제한 시간을 넘기면 빠진 로그로 검증하지 않게 실패한다 */
private fun awaitEmpty(unfinished: Set<String>) {
    val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(WAIT_SECONDS)

    while (unfinished.isNotEmpty() && System.nanoTime() < deadline) Thread.sleep(POLL_MILLIS)

    assertThat(unfinished).describedAs("ACCESS 로그가 남지 않은 요청 ID").isEmpty()
}
