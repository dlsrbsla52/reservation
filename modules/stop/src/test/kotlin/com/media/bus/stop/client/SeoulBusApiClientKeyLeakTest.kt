package com.media.bus.stop.client

import com.media.bus.common.exceptions.ServiceException
import com.media.bus.stop.result.StopResult
import org.apache.logging.log4j.LogManager
import org.apache.logging.log4j.core.LogEvent
import org.apache.logging.log4j.core.Logger
import org.apache.logging.log4j.core.appender.AbstractAppender
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.catchThrowable
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import java.net.ServerSocket

@DisplayName("SeoulBusApiClient — 호출 실패 시 API 키 노출 방지")
class SeoulBusApiClientKeyLeakTest {

    @Test
    fun `접속에 실패해도 예외와 로그에 API 키가 남지 않는다`() {
        val closedPort = ServerSocket(0).use { it.localPort }
        val client = SeoulBusApiClient(SeoulApiProperties(key = DUMMY_KEY, baseUrl = "http://127.0.0.1:$closedPort"))
        val logs = mutableListOf<String>()
        val appender = object : AbstractAppender("키노출검증", null, null, false, emptyArray()) {
            override fun append(event: LogEvent) {
                logs += event.message.formattedMessage + event.thrown?.stackTraceToString().orEmpty()
            }
        }
        val logger = LogManager.getLogger(SeoulBusApiClient::class.java) as Logger
        appender.start()
        logger.addAppender(appender)

        val thrown = try {
            catchThrowable { client.fetchTotalCount() }
        } finally {
            logger.removeAppender(appender)
            appender.stop()
        }

        assertThat(thrown).isInstanceOf(ServiceException::class.java)
        assertThat((thrown as ServiceException).result).isEqualTo(StopResult.SEOUL_API_ERROR)
        assertThat(thrown.stackTraceToString()).doesNotContain(DUMMY_KEY)
        assertThat(logs).isNotEmpty().noneMatch { it.contains(DUMMY_KEY) }
    }

    private companion object {

        const val DUMMY_KEY = "dummy-seoul-api-key"
    }
}
