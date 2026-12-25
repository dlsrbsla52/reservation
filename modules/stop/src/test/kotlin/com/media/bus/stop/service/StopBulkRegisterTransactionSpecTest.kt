package com.media.bus.stop.service

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.catchThrowable
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import java.sql.SQLException

/** 실제 Spring 트랜잭션 프록시로 이은 일괄 등록이 페이지마다 따로 커밋하는지 확인한다. 테스트는 트랜잭션을 대신 열지 않는다 */
@DisplayName("공공 API 정류소 일괄 등록의 트랜잭션 경계")
class StopBulkRegisterTransactionSpecTest {

    private val env = StopBulkTestEnv.h2()

    @AfterEach
    fun close() {
        env.close()
    }

    @Test
    fun `둘째 페이지가 DB 제약에 걸리면 첫 페이지만 남고 둘째 페이지의 정상 행도 남지 않는다`() {
        env.stubApi(
            2,
            listOf(5),
            listOf(bulkRow(1), bulkRow(2)),
            listOf(bulkRow(3), bulkRow(4, name = StopBulkTestEnv.UNSAVABLE_NAME)),
            listOf(bulkRow(5)),
        )

        val thrown = catchThrowable { env.service.registerAllFromPublicApi() }

        assertThat(sqlStateOf(thrown)).isEqualTo(H2_CHECK_VIOLATION)
        assertThat(env.savedStopNos()).containsExactly(bulkStopNo(1), bulkStopNo(2))
    }

    private fun sqlStateOf(error: Throwable?): String? =
        generateSequence(error) { it.cause }.filterIsInstance<SQLException>().firstNotNullOfOrNull { it.sqlState }

    private companion object {

        const val H2_CHECK_VIOLATION = "23513"
    }
}
