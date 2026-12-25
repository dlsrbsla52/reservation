package com.media.bus.iam.audit.service

import com.media.bus.common.test.CapturedLog
import com.media.bus.common.test.LogCapture
import com.media.bus.iam.audit.AuditAction
import com.media.bus.iam.audit.AuditTargetType
import io.mockk.every
import io.mockk.mockk
import org.apache.logging.log4j.Level
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.springframework.dao.DataAccessResourceFailureException
import java.util.*

/** 감사 저장이 실패했을 때 무엇을 바꿨는지 로그로 찾을 수 있고 detail 값은 새지 않는지 확인한다 */
@DisplayName("감사 저장 실패 로그")
class AuditWriteFailureSpecTest {

    private val auditLogWriter = mockk<AuditLogWriter>()
    private val service = AuditLogService(auditLogWriter)
    private val adminId = UUID.randomUUID()
    private val targetId = UUID.randomUUID()

    init {
        every { auditLogWriter.write(any(), any(), any(), any(), any(), any(), any(), any(), any()) } throws
            DataAccessResourceFailureException("테스트 장애")
    }

    @Test
    fun `작업 기록이 실패하면 ERROR 로그에 action과 targetId가 있고 detail 값은 없으며 예외가 나가지 않는다`() {
        val logs = LogCapture.of(AuditLogService::class) {
            service.adminAction(adminId, AuditAction.INQUIRY_DELETE, AuditTargetType.INQUIRY, targetId, "note" to SECRET_BEFORE)
        }

        assertFailureLogged(logs, AuditAction.INQUIRY_DELETE)
    }

    @Test
    fun `전후 값 기록이 실패하면 ERROR 로그에 action과 targetId가 있고 전후 값은 없으며 예외가 나가지 않는다`() {
        val logs = LogCapture.of(AuditLogService::class) {
            service.adminChange(
                adminId,
                AuditAction.SALES_AGENCY_CHANGE,
                AuditTargetType.SALES_AGENCY,
                targetId,
                mapOf("name" to SECRET_BEFORE),
                mapOf("name" to SECRET_AFTER),
            )
        }

        assertFailureLogged(logs, AuditAction.SALES_AGENCY_CHANGE)
    }

    private fun assertFailureLogged(logs: List<CapturedLog>, action: String) {
        val errors = logs.filter { it.level == Level.ERROR }
        assertThat(errors).hasSize(1)
        assertThat(errors.single().message).contains(action, targetId.toString())

        val everything = logs.joinToString("\n") { "${it.message}\n${it.thrown?.stackTraceToString().orEmpty()}" }
        assertThat(everything).doesNotContain(SECRET_BEFORE, SECRET_AFTER)
    }

    private companion object {

        const val SECRET_BEFORE = "바꾸기전비밀값"
        const val SECRET_AFTER = "바꾼뒤비밀값"
    }
}
