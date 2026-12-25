package com.media.bus.stop.service

import com.media.bus.common.test.LogCapture
import com.media.bus.stop.repository.StopRepository
import org.apache.logging.log4j.Level
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

/** 정류장 번호를 비우고 등록한다는 경고에 공공 API가 준 값이 한 줄로 정리돼 들어가는지 확인한다 */
@DisplayName("공공 API 정류소 한 페이지 저장의 경고 로그")
class StopBulkPersistLogSpecTest {

    private val env = StopBulkTestEnv.h2()
    private val service = StopBulkPersistService(StopRepository())

    @AfterEach
    fun close() {
        env.close()
    }

    @Test
    fun `정류소 이름과 nodeId의 줄바꿈과 제어 문자는 공백으로 바뀌어 남는다`() {
        val message = warningOf(name = "가나\r\n위조\u2028정류\u001B장", nodeId = "900\n01\u0007X")

        assertThat(message).contains(bulkStopNo(1), "가나 위조 정류 장", "900 01 X")
        assertThat(message.filter { it.isISOControl() || it == '\u2028' }).isEmpty()
    }

    @Test
    fun `긴 nodeId는 50자까지만 남는다`() {
        val message = warningOf(name = "가나 정류장", nodeId = "9".repeat(51))

        assertThat(message).contains("9".repeat(50) + "…").doesNotContain("9".repeat(51))
    }

    private fun warningOf(name: String, nodeId: String): String {
        val logs = LogCapture.of(StopBulkPersistService::class, Level.WARN) {
            env.tx { service.persistPage(listOf(bulkRow(1, name, nodeId))) }
        }

        return logs.single { it.level == Level.WARN }.message
    }
}
