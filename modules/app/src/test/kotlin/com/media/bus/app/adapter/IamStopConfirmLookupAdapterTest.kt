package com.media.bus.app.adapter

import com.media.bus.common.exceptions.ServiceException
import com.media.bus.common.result.type.CommonResult
import com.media.bus.iam.port.dto.stop.StopConfirmValueInfo
import com.media.bus.stop.dto.response.BusStopResponse
import com.media.bus.stop.grade.dto.ManagedStopInfo
import com.media.bus.stop.grade.dto.StopUnitPrice
import com.media.bus.stop.grade.entity.enums.SalesGrade
import com.media.bus.stop.grade.entity.enums.UnitPriceSource
import com.media.bus.stop.grade.service.GradePriceService
import com.media.bus.stop.grade.service.ManagedStopQueryService
import com.media.bus.stop.service.StopService
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.math.BigDecimal
import java.time.LocalDate
import java.time.OffsetDateTime
import java.util.*

/** iam 부킹 확정 → stop 정류장 값 어댑터 계약 테스트 */
@DisplayName("IamStopConfirmLookupAdapter")
class IamStopConfirmLookupAdapterTest {

    private val stopService = mockk<StopService>()
    private val managedStopQueryService = mockk<ManagedStopQueryService>()
    private val gradePriceService = mockk<GradePriceService>()
    private val adapter = IamStopConfirmLookupAdapter(stopService, managedStopQueryService, gradePriceService)
    private val date = LocalDate.of(2030, 3, 31)
    private val stopPriced = UUID.randomUUID()
    private val gradePriced = UUID.randomUUID()
    private val unpriced = UUID.randomUUID()
    private val ids = setOf(stopPriced, gradePriced, unpriced)

    @Test
    fun `정류장 예외 단가가 있으면 STOP이고 없으면 기준일의 등급별 단가 GRADE이며 둘 다 없으면 단가와 출처가 비고 나머지 칸을 옮긴다`() {
        every { stopService.getBusStopsByIds(ids) } returns listOf(
            stop(stopPriced, "100000001", "10001", BigDecimal("150000.00")),
            stop(gradePriced, "100000002", null, null),
            stop(unpriced, "100000003", "10003", null),
        )
        every { managedStopQueryService.findInfoByIds(ids) } returns mapOf(
            stopPriced to ManagedStopInfo(SalesGrade.SA, true),
            gradePriced to ManagedStopInfo(SalesGrade.B, true),
        )
        every { managedStopQueryService.findRegionNames(ids) } returns mapOf(stopPriced to "더미시 더미구")
        every { gradePriceService.findUnitPrices(ids, date) } returns mapOf(
            stopPriced to StopUnitPrice(stopPriced, BigDecimal("999000.00"), UnitPriceSource.STOP_PRICE),
            gradePriced to StopUnitPrice(gradePriced, BigDecimal("140000.00"), UnitPriceSource.GRADE_PRICE),
        )

        val values = adapter.findConfirmValues(listOf(stopPriced, gradePriced, unpriced, stopPriced), date)

        assertThat(values).isEqualTo(
            mapOf(
                stopPriced to StopConfirmValueInfo(
                    stopPriced,
                    "100000001",
                    "10001",
                    "더미 정류장 100000001",
                    "SA",
                    "더미시 더미구",
                    BigDecimal("150000.00"),
                    "STOP",
                ),
                gradePriced to StopConfirmValueInfo(
                    gradePriced,
                    "100000002",
                    null,
                    "더미 정류장 100000002",
                    "B",
                    null,
                    BigDecimal("140000.00"),
                    "GRADE",
                ),
                unpriced to StopConfirmValueInfo(unpriced, "100000003", "10003", "더미 정류장 100000003", null, null, null, null),
            ),
        )
    }

    @Test
    fun `stop에 없는 정류장은 맵에 없고 빈 입력이면 제공자를 부르지 않는다`() {
        val known = setOf(stopPriced, unpriced)
        every { stopService.getBusStopsByIds(known) } returns listOf(stop(stopPriced, "100000001", "10001", null))
        every { managedStopQueryService.findInfoByIds(known) } returns emptyMap()
        every { managedStopQueryService.findRegionNames(known) } returns emptyMap()
        every { gradePriceService.findUnitPrices(known, date) } returns emptyMap()

        val values = adapter.findConfirmValues(known, date)
        val empty = adapter.findConfirmValues(emptyList(), date)

        assertThat(values.keys).containsExactly(stopPriced)
        assertThat(empty).isEmpty()
        verify(exactly = 1) { stopService.getBusStopsByIds(any()) }
    }

    @Test
    fun `제공자의 5xx는 500 00100으로 바뀐다`() {
        every { stopService.getBusStopsByIds(ids) } throws ServiceException(CommonResult.SERVICE_ERROR)

        val failed = assertThrows<ServiceException> { adapter.findConfirmValues(ids, date) }

        assertThat(failed.result).isEqualTo(CommonResult.ERROR)
    }

    private fun stop(
        id: UUID,
        stopId: String,
        arsNo: String?,
        unitPrice: BigDecimal?,
    ) = BusStopResponse(
        id = id,
        stopId = stopId,
        stopName = "더미 정류장 $stopId",
        xCrd = "126.9000000",
        yCrd = "37.5000000",
        arsNo = arsNo,
        stopsType = "MANUAL",
        createdAt = CREATED_AT,
        updatedAt = CREATED_AT,
        unitPrice = unitPrice,
    )

    private companion object {

        val CREATED_AT: OffsetDateTime = OffsetDateTime.parse("2030-03-01T10:00:00+09:00")
    }
}
