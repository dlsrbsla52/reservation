package com.media.bus.stop.service

import com.media.bus.common.exceptions.BusinessException
import com.media.bus.stop.dto.request.SimpleStopCreateRequest
import com.media.bus.stop.entity.StopTable
import com.media.bus.stop.entity.enums.ChangeSource
import com.media.bus.stop.entity.enums.StopSource
import com.media.bus.stop.entity.enums.StopType
import com.media.bus.stop.grade.GradeTestDatabase
import com.media.bus.stop.grade.GradeTestDatabase.Companion.standardId
import com.media.bus.stop.guard.StopCommandGuard
import com.media.bus.stop.repository.StopPriceRepository
import com.media.bus.stop.repository.StopRepository
import com.media.bus.stop.result.StopResult
import io.mockk.justRun
import io.mockk.mockk
import org.assertj.core.api.Assertions.assertThat
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.junit.jupiter.api.assertThrows
import java.util.*

/** 정류장 수기 등록이 저장하는 값과 중복 처리를 H2로 확인한다. 이름과 번호는 지어낸 값이다 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@DisplayName("정류장 수기 등록")
class StopSimpleRegisterSpecTest {

    private val db = GradeTestDatabase()
    private val service = StopService(StopRepository(), StopPriceRepository(), StopCommandGuard(StopRepository()))
    private val adminId = UUID.randomUUID()

    @BeforeEach
    fun clear() {
        db.clear()
    }

    @Test
    fun `보낸 값을 그대로 저장하고 출처는 MANUAL이며 번호의 앞뒤 공백을 뺀다`() {
        register(request(arsNo = " 90001 "))

        assertThat(savedStops()).containsExactly(
            SavedStop(
                stopId = standardId(1),
                name = "더미 정류장",
                xCrd = "127.1234567",
                yCrd = "37.1234567",
                arsNo = "90001",
                type = StopType.VILLAGE_BUS,
                source = StopSource.MANUAL,
                registeredBy = adminId,
                registeredBySource = ChangeSource.USER,
            ),
        )
    }

    @Test
    fun `번호가 없거나 비었거나 공백뿐이면 null로 저장한다`() {
        listOf(null, "", "   ").forEachIndexed { index, blank -> register(request(standardId(index + 1), arsNo = blank)) }

        assertThat(savedStops().map { it.arsNo }).hasSize(3).containsOnlyNulls()
    }

    @Test
    fun `이미 있는 정류장 ID로 등록하면 STOP_ALREADY_EXISTS이고 처음 값 한 줄 그대로다`() {
        register(request())
        val before = savedStops()

        val error = assertThrows<BusinessException> { register(request(name = "다른 이름")) }

        assertThat(error.result).isEqualTo(StopResult.STOP_ALREADY_EXISTS)
        assertThat(savedStops()).hasSize(1).isEqualTo(before)
    }

    @Test
    fun `중복 확인 뒤에 다른 요청이 먼저 저장했으면 STOP_ALREADY_EXISTS이고 처음 값 한 줄 그대로다`() {
        register(request())
        val before = savedStops()
        val passingGuard = mockk<StopCommandGuard>()
        justRun { passingGuard.validateNotDuplicate(any()) }
        val lateService = StopService(StopRepository(), StopPriceRepository(), passingGuard)

        val error = assertThrows<BusinessException> { db.tx { lateService.createOneStop(adminId, request(name = "다른 이름")) } }

        assertThat(error.result).isEqualTo(StopResult.STOP_ALREADY_EXISTS)
        assertThat(savedStops()).hasSize(1).isEqualTo(before)
    }

    private data class SavedStop(
        val stopId: String,
        val name: String,
        val xCrd: String,
        val yCrd: String,
        val arsNo: String?,
        val type: StopType,
        val source: StopSource,
        val registeredBy: UUID?,
        val registeredBySource: ChangeSource,
    )

    private fun request(
        stopId: String = standardId(1),
        name: String = "더미 정류장",
        arsNo: String? = "90001",
    ) = SimpleStopCreateRequest(stopId, name, "127.1234567", "37.1234567", arsNo, StopType.VILLAGE_BUS)

    private fun register(request: SimpleStopCreateRequest) = db.tx { service.createOneStop(adminId, request) }

    private fun savedStops(): List<SavedStop> = db.tx {
        StopTable.selectAll().map {
            SavedStop(
                stopId = it[StopTable.stopId],
                name = it[StopTable.stopName],
                xCrd = it[StopTable.xCrd].toPlainString(),
                yCrd = it[StopTable.yCrd].toPlainString(),
                arsNo = it[StopTable.arsNo],
                type = it[StopTable.stopsType],
                source = it[StopTable.stopSource],
                registeredBy = it[StopTable.registeredById],
                registeredBySource = it[StopTable.registeredBySource],
            )
        }
    }
}
