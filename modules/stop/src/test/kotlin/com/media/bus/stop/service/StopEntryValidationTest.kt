package com.media.bus.stop.service

import com.media.bus.common.exceptions.BusinessException
import com.media.bus.common.result.type.CommonResult
import com.media.bus.stop.dto.request.SimpleStopCreateRequest
import com.media.bus.stop.entity.StopEntity
import com.media.bus.stop.entity.enums.StopType
import com.media.bus.stop.grade.GradeTestDatabase
import com.media.bus.stop.guard.StopCommandGuard
import com.media.bus.stop.guard.StopPriceCommandGuard
import com.media.bus.stop.repository.StopPriceRepository
import com.media.bus.stop.repository.StopRepository
import com.media.bus.stop.result.StopResult
import io.mockk.every
import io.mockk.justRun
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.slot
import io.mockk.verify
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.math.BigDecimal
import java.util.*

/** stop 진입점 입력 검증 테스트 */
@DisplayName("stop 진입점 입력 검증")
class StopEntryValidationTest {

    private val stopRepository = mockk<StopRepository>()
    private val stopPriceRepository = mockk<StopPriceRepository>()
    private val stopCommandGuard = mockk<StopCommandGuard>()
    private val stopPriceCommandGuard = mockk<StopPriceCommandGuard>()
    private val stopService = StopService(stopRepository, stopPriceRepository, stopCommandGuard)
    private val stopPriceService = StopPriceService(stopPriceRepository, stopPriceCommandGuard)

    @Test
    fun `일괄 조회는 빈 목록과 200개 초과를 저장소 조회 전에 거절한다`() {
        val empty = assertThrows<BusinessException> { stopService.getBusStopsByIds(emptyList()) }
        assertThat(empty.result).isEqualTo(CommonResult.VALIDATION_FAIL)

        assertThrows<BusinessException> { stopService.getBusStopsByIds(List(201) { UUID.randomUUID() }) }

        verify(exactly = 0) { stopRepository.findByIdIn(any()) }
    }

    @Test
    fun `단가가 0 이하면 정류소 존재 검사 전에 거절한다`() {
        val stopId = UUID.randomUUID()

        assertThrows<BusinessException> { stopPriceService.createPrice(stopId, BigDecimal.ZERO, null) }
        assertThrows<BusinessException> { stopPriceService.updatePrice(stopId, BigDecimal("-1"), null) }

        verify(exactly = 0) { stopPriceCommandGuard.validateStopExists(any()) }
        verify(exactly = 0) { stopPriceCommandGuard.validateExists(any()) }
    }

    @Test
    fun `단건 등록 요청이 길이 제약을 어기면 중복 검사 전에 거절한다`() {
        val request = createRequest().copy(stopName = "가".repeat(51))

        val ex = assertThrows<BusinessException> { stopService.createOneStop(UUID.randomUUID(), request) }

        assertThat(ex.result).isEqualTo(CommonResult.VALIDATION_FAIL)
        verify(exactly = 0) { stopCommandGuard.validateNotDuplicate(any()) }
    }

    @Test
    fun `단건 등록의 stopId 가 9자리 표준 정류소 ID가 아니면 400 S0018 이고 중복 검사 전에 거절한다`() {
        listOf("11833", "11000066", "1100006690", "11000066a", "", " ", "1".repeat(51)).forEach { stopId ->
            val ex = assertThrows<BusinessException> { stopService.createOneStop(UUID.randomUUID(), createRequest(stopId = stopId)) }

            assertThat(ex.result).isEqualTo(StopResult.INVALID_STANDARD_STOP_ID)
            assertThat(ex.httpStatus.value()).isEqualTo(400)
        }
        verify(exactly = 0) { stopCommandGuard.validateNotDuplicate(any()) }
    }

    @Test
    fun `단건 등록의 arsNo 가 5자리 숫자가 아니면 400 S0019 이고 중복 검사 전에 거절한다`() {
        listOf("1183", "118330", "1183a", "118 33", "1".repeat(51)).forEach { arsNo ->
            val ex = assertThrows<BusinessException> { stopService.createOneStop(UUID.randomUUID(), createRequest(arsNo = arsNo)) }

            assertThat(ex.result).isEqualTo(StopResult.INVALID_ARS_NO)
        }
        verify(exactly = 0) { stopCommandGuard.validateNotDuplicate(any()) }
    }

    @Test
    fun `단건 등록의 arsNo 가 비었거나 공백뿐이면 null 로 등록하고 앞뒤 공백은 빼서 등록한다`() {
        val expected = mapOf(null to null, "" to null, "   " to null, "11833" to "11833", " 11833 " to "11833")
        val saved = slot<SimpleStopCreateRequest>()
        val db = GradeTestDatabase()
        justRun { stopCommandGuard.validateNotDuplicate("100000012") }

        mockkObject(StopEntity.Companion) {
            every { StopEntity.createFromRequest(capture(saved), any()) } returns mockk()

            expected.forEach { (input, stored) ->
                db.tx { stopService.createOneStop(UUID.randomUUID(), createRequest(arsNo = input)) }

                assertThat(saved.captured.arsNo).describedAs("입력 [%s]", input).isEqualTo(stored)
            }
        }
    }

    private fun createRequest(stopId: String = "100000012", arsNo: String? = "11833") = SimpleStopCreateRequest(
        stopId = stopId,
        stopName = "강남역",
        xCrd = "127.0276",
        yCrd = "37.4979",
        arsNo = arsNo,
        stopsType = StopType.CENTER_LANE,
    )
}
