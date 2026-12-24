package com.media.bus.iam.admin.facade

import com.media.bus.common.exceptions.ServiceException
import com.media.bus.common.result.type.CommonResult
import com.media.bus.iam.admin.dto.ExistingSaleRow
import com.media.bus.iam.admin.dto.ExistingSaleRowOutcome
import com.media.bus.iam.audit.AuditAction
import com.media.bus.iam.audit.AuditTargetType
import com.media.bus.iam.audit.service.AuditLogService
import com.media.bus.iam.port.ExistingSaleAdminPort
import com.media.bus.iam.port.StopGradeAdminPort
import com.media.bus.iam.port.dto.reservation.ExistingSaleSlotResult
import com.media.bus.iam.port.dto.reservation.ExistingSaleSlotRow
import com.media.bus.iam.port.dto.stop.GradeCandidateInfo
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.time.LocalDate
import java.util.*

/** 기존 판매분 Facade의 정류장 고르기와 포트 결과 결합 */
@DisplayName("AdminExistingSaleFacade")
class AdminExistingSaleFacadeTest {

    private val gradePort = mockk<StopGradeAdminPort>()
    private val salePort = mockk<ExistingSaleAdminPort>()
    private val auditLogService = mockk<AuditLogService>(relaxUnitFun = true)
    private val facade = AdminExistingSaleFacade(gradePort, salePort, auditLogService)

    private val registeredId = UUID.randomUUID()
    private val renamedId = UUID.randomUUID()
    private val registered = GradeCandidateInfo("900000001", "01234", "테스트 정류장 가", registeredId)
    private val renamed = GradeCandidateInfo("900000002", "12345", "\n테스트 정류장 나 ", renamedId)
    private val missing = GradeCandidateInfo("900000003", "23456", "테스트 정류장 다", null)

    @Test
    fun `넣을 줄만 요청 순서대로 정리한 등급표 이름과 읽은 종료일로 넘기고 결과를 제자리에 돌려놓는다`() {
        every { gradePort.findGradeCandidates(setOf("01234", "12345", "23456")) } returns
            listOf(registered, renamed, missing).associate { it.arsNo to listOf(it) }
        val sent = listOf(
            ExistingSaleSlotRow(renamedId, "테스트 정류장 나", LocalDate.of(2027, 3, 31)),
            ExistingSaleSlotRow(registeredId, "테스트 정류장 가", LocalDate.of(2027, 1, 31)),
        )
        every { salePort.importAll(sent) } returns listOf(
            ExistingSaleSlotResult(renamedId, "CREATED", UUID.randomUUID(), true),
            ExistingSaleSlotResult(registeredId, "ALREADY_SOLD", null, false),
        )
        val adminId = UUID.randomUUID()
        val rows = listOf(
            ExistingSaleRow(" 12345 ", "다른 이름", " 27.03.31 ", true),
            ExistingSaleRow("1234", "테스트 정류장 가", "2027.01.31", null),
            ExistingSaleRow("01234", "테스트 정류장 가", "2027-02-28", null),
            ExistingSaleRow("23456", "다른 이름", "2027-01-31", null),
            ExistingSaleRow("01234", "테스트 정류장 가", "10000-01-31", null),
        )

        val response = facade.importAll(adminId, rows)

        assertThat(response.results.map { it.outcome }).containsExactly(
            ExistingSaleRowOutcome.CREATED,
            ExistingSaleRowOutcome.ALREADY_SOLD,
            ExistingSaleRowOutcome.DUPLICATED,
            ExistingSaleRowOutcome.NOT_REGISTERED,
            ExistingSaleRowOutcome.INVALID,
        )
        assertThat(response.results.map { it.hasActiveBooking }).containsExactly(true, false, false, false, false)
        assertThat(response.results.map { it.matchedStopName })
            .containsExactly("테스트 정류장 나", "테스트 정류장 가", "테스트 정류장 가", "테스트 정류장 다", null)
        assertThat(response.results.map { it.arsNo to it.endDate }.first()).isEqualTo(" 12345 " to " 27.03.31 ")
        assertThat(response.createdCount to response.readyCount).isEqualTo(1 to 0)
        verify(exactly = 1) {
            auditLogService.adminAction(
                adminId,
                AuditAction.EXISTING_SALE_IMPORT,
                AuditTargetType.CONTRACT,
                null,
                "rowCount" to 5,
                "createdCount" to 1,
                "failedCount" to 0,
            )
        }
    }

    @Test
    fun `넣을 줄이 없으면 reservation을 부르지 않고 미리보기는 감사 로그를 남기지 않는다`() {
        every { gradePort.findGradeCandidates(setOf("01234")) } returns mapOf("01234" to listOf(registered))

        val response = facade.preview(listOf(ExistingSaleRow("01234", "다른 이름", "2027-01-31", false)))

        assertThat(response.results.single().outcome).isEqualTo(ExistingSaleRowOutcome.NAME_DIFFERENT)
        assertThat(response.results.single().standardStopId).isEqualTo(registered.standardStopId)
        verify(exactly = 0) { salePort.preview(any()) }
        verify(exactly = 0) { auditLogService.adminAction(any(), any(), any(), any(), *anyVararg()) }
    }

    @Test
    fun `reservation이 보낸 줄 수와 다른 결과를 주면 500 일반 오류다`() {
        every { gradePort.findGradeCandidates(setOf("01234")) } returns mapOf("01234" to listOf(registered))
        every { salePort.preview(any()) } returns emptyList()

        val error = assertThrows<ServiceException> {
            facade.preview(listOf(ExistingSaleRow("01234", "테스트 정류장 가", "2027-01-31", null)))
        }

        assertThat(error.result).isEqualTo(CommonResult.ERROR)
    }
}
