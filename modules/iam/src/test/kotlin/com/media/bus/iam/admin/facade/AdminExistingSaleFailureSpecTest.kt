package com.media.bus.iam.admin.facade

import com.media.bus.iam.admin.dto.ExistingSaleResponse
import com.media.bus.iam.admin.dto.ExistingSaleRow
import com.media.bus.iam.admin.dto.ExistingSaleRowOutcome
import com.media.bus.iam.audit.AuditAction
import com.media.bus.iam.audit.service.AuditLogService
import com.media.bus.iam.audit.service.AuditLogWriter
import com.media.bus.iam.port.ExistingSaleAdminPort
import com.media.bus.iam.port.StopGradeAdminPort
import com.media.bus.iam.port.dto.reservation.ExistingSaleSlotResult
import com.media.bus.iam.port.dto.stop.GradeCandidateInfo
import io.mockk.every
import io.mockk.mockk
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import tools.jackson.databind.json.JsonMapper
import java.util.*

/** reservation이 FAILED를 섞어 돌려줘도 응답과 감사 로그가 남는지 본다. 감사 로그는 실제로 저장하는 값으로 확인한다 */
@DisplayName("기존 판매분 넣기 실패의 응답과 감사 로그")
class AdminExistingSaleFailureSpecTest {

    private val gradePort = mockk<StopGradeAdminPort>()
    private val salePort = mockk<ExistingSaleAdminPort>()
    private val auditLogWriter = mockk<AuditLogWriter>()
    private val facade = AdminExistingSaleFacade(gradePort, salePort, AuditLogService(auditLogWriter))

    private val written = mutableListOf<Pair<String, String>>()
    private val stops = listOf(
        GradeCandidateInfo("900000001", "01234", "테스트 정류장 가", UUID.randomUUID()),
        GradeCandidateInfo("900000002", "12345", "테스트 정류장 나", UUID.randomUUID()),
    )

    init {
        every { gradePort.findGradeCandidates(any()) } returns stops.associate { it.arsNo to listOf(it) }
        every { auditLogWriter.write(any(), any(), any(), any(), any(), any(), any(), any(), any()) } answers {
            written += thirdArg<String>() to arg<String?>(8).orEmpty()
        }
    }

    /** 두 줄을 넣고 포트가 [outcomes]를 차례로 돌려준 응답을 준다 */
    private fun importWith(vararg outcomes: String): ExistingSaleResponse {
        every { salePort.importAll(any()) } returns stops.zip(outcomes.toList()).map { (stop, outcome) ->
            ExistingSaleSlotResult(checkNotNull(stop.stopId), outcome, UUID.randomUUID().takeIf { outcome == "CREATED" }, false)
        }

        return facade.importAll(UUID.randomUUID(), stops.map { ExistingSaleRow(it.arsNo, it.stopName, "2027-01-31", null) })
    }

    /** 감사 로그가 한 번 남았고 건수가 맞는지 확인한다 */
    private fun assertAudited(createdCount: Int, failedCount: Int) {
        val (action, detail) = written.single()
        val counts = JsonMapper.shared().readValue(detail, Map::class.java)

        assertThat(action).isEqualTo(AuditAction.EXISTING_SALE_IMPORT)
        assertThat(counts["rowCount"]).isEqualTo(2)
        assertThat(counts["createdCount"]).isEqualTo(createdCount)
        assertThat(counts["failedCount"]).isEqualTo(failedCount)
    }

    @Test
    fun `일부가 FAILED여도 예외 없이 줄마다 결과를 주고 넣은 수만 센다`() {
        val response = importWith("CREATED", "FAILED")

        assertThat(response.results.map { it.outcome }).containsExactly(ExistingSaleRowOutcome.CREATED, ExistingSaleRowOutcome.FAILED)
        assertThat(response.createdCount).isEqualTo(1)
    }

    @Test
    fun `일부가 FAILED여도 감사 로그에 줄 수와 넣은 수와 실패한 수가 한 번 남는다`() {
        importWith("CREATED", "FAILED")

        assertAudited(createdCount = 1, failedCount = 1)
    }

    @Test
    fun `모두 FAILED여도 감사 로그가 남는다`() {
        importWith("FAILED", "FAILED")

        assertAudited(createdCount = 0, failedCount = 2)
    }

    @Test
    fun `실패가 없으면 감사 로그의 실패한 수는 0이다`() {
        importWith("CREATED", "ALREADY_SOLD")

        assertAudited(createdCount = 1, failedCount = 0)
    }
}
