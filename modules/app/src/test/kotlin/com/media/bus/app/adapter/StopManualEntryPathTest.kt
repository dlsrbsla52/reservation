package com.media.bus.app.adapter

import com.media.bus.common.exceptions.BusinessException
import com.media.bus.common.validation.InputValidator
import com.media.bus.iam.admin.dto.CreateSimpleStopRequest
import com.media.bus.iam.admin.facade.AdminStopPriceFacade
import com.media.bus.iam.audit.service.AuditLogService
import com.media.bus.stop.dto.request.SimpleStopCreateRequest
import com.media.bus.stop.entity.StopEntity
import com.media.bus.stop.entity.enums.StopType
import com.media.bus.stop.guard.StopCommandGuard
import com.media.bus.stop.service.StopService
import io.mockk.CapturingSlot
import io.mockk.every
import io.mockk.justRun
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.slot
import org.assertj.core.api.Assertions.assertThat
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.transactions.TransactionManager
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import java.util.*

/** 정류소 수기 등록의 같은 입력이 stop 진입점 직접 호출과 iam 관리자 경로(요청 검증 → Facade → 포트 어댑터)에서 같은 결과를 내는지 확인한다 */
@DisplayName("정류소 수기 등록 경로 일치")
class StopManualEntryPathTest {

    private val database = Database.connect("jdbc:h2:mem:stop_manual_entry_path;MODE=PostgreSQL", driver = "org.h2.Driver")
    private val stopCommandGuard = mockk<StopCommandGuard>().also { justRun { it.validateNotDuplicate(any()) } }
    private val stopService = StopService(mockk(), mockk(), stopCommandGuard)
    private val auditLogService = mockk<AuditLogService>(relaxUnitFun = true)
    private val facade = AdminStopPriceFacade(IamStopAdminAdapter(stopService, mockk(), mockk(), mockk(), mockk()), auditLogService)

    @AfterEach
    fun unregisterDatabase() {
        TransactionManager.closeAndUnregister(database)
    }

    @Test
    fun `arsNo 는 두 경로 모두 비었거나 공백뿐이면 null 로 앞뒤 공백은 빼서 저장하고 형식이 다르면 S0019 다`() {
        val expected = mapOf(
            null to "saved:null",
            "" to "saved:null",
            "   " to "saved:null",
            "11833" to "saved:11833",
            " 11833 " to "saved:11833",
            "1183" to "S0019",
            "118330" to "S0019",
            "1183a" to "S0019",
            "1".repeat(51) to "S0019",
        )

        assertSameOnBothPaths(expected) { arsNo -> STOP_ID to arsNo }
    }

    @Test
    fun `stopId 가 비었거나 9자리 숫자가 아니면 길이와 상관없이 두 경로 모두 S0018 이다`() {
        val expected = listOf<String?>("", " ", "11833", "1100006690", "1".repeat(51)).associateWith { "S0018" }

        assertSameOnBothPaths(expected) { stopId -> checkNotNull(stopId) to ARS_NO }
    }

    private fun assertSameOnBothPaths(expected: Map<String?, String>, keys: (String?) -> Pair<String, String?>) {
        val saved = slot<SimpleStopCreateRequest>()
        mockkObject(StopEntity.Companion) {
            every { StopEntity.createFromRequest(capture(saved), any()) } returns mockk()

            expected.forEach { (input, result) ->
                val (stopId, arsNo) = keys(input)
                val direct = outcome(saved) { stopService.createOneStop(UUID.randomUUID(), stopRequest(stopId, arsNo)) }
                val viaIam = outcome(saved) {
                    val request = iamRequest(stopId, arsNo)
                    InputValidator.validate(request)
                    facade.createSimpleStop(request.toPortRequest(), UUID.randomUUID())
                }

                assertThat(direct).describedAs("stop 진입점 입력 [%s]", input).isEqualTo(result)
                assertThat(viaIam).describedAs("iam 관리자 경로 입력 [%s]", input).isEqualTo(result)
            }
        }
    }

    private fun outcome(saved: CapturingSlot<SimpleStopCreateRequest>, call: () -> Unit): String {
        saved.clear()

        return runCatching { transaction(database) { call() } }.fold(
            onSuccess = { "saved:${saved.captured.arsNo}" },
            onFailure = { ex -> (ex as? BusinessException)?.result?.code ?: throw ex },
        )
    }

    private fun stopRequest(stopId: String, arsNo: String?) =
        SimpleStopCreateRequest(stopId, "강남역", "127.0276", "37.4979", arsNo, StopType.CENTER_LANE)

    private fun iamRequest(stopId: String, arsNo: String?) =
        CreateSimpleStopRequest(stopId, "강남역", "127.0276", "37.4979", arsNo, StopType.CENTER_LANE.name)

    companion object {

        private const val STOP_ID = "100000012"
        private const val ARS_NO = "11833"
    }
}
