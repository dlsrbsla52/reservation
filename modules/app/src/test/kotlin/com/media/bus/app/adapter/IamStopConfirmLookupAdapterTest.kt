package com.media.bus.app.adapter

import com.media.bus.common.exceptions.BusinessException
import com.media.bus.common.exceptions.ServiceException
import com.media.bus.common.result.type.CommonResult
import com.media.bus.iam.port.dto.stop.StopConfirmValueInfo
import com.media.bus.stop.grade.dto.StopConfirmValue
import com.media.bus.stop.grade.entity.enums.SalesGrade
import com.media.bus.stop.grade.entity.enums.UnitPriceSource
import com.media.bus.stop.grade.service.StopConfirmQueryService
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.math.BigDecimal
import java.time.LocalDate
import java.util.*

/** iam 부킹 확정 → stop 정류장 값 어댑터 계약 테스트 */
@DisplayName("IamStopConfirmLookupAdapter")
class IamStopConfirmLookupAdapterTest {

    private val stopConfirmQueryService = mockk<StopConfirmQueryService>()
    private val adapter = IamStopConfirmLookupAdapter(stopConfirmQueryService)
    private val date = LocalDate.of(2030, 3, 31)
    private val stopPriced = UUID.randomUUID()
    private val gradePriced = UUID.randomUUID()
    private val unpriced = UUID.randomUUID()
    private val ids = setOf(stopPriced, gradePriced, unpriced)

    @Test
    fun `예외 단가는 STOP이고 등급별 단가는 GRADE이며 둘 다 없으면 단가와 출처가 비고 나머지 칸을 옮긴다`() {
        every { stopConfirmQueryService.findConfirmValues(ids, date) } returns mapOf(
            stopPriced to StopConfirmValue(
                stopId = stopPriced,
                standardStopId = "900000001",
                arsNo = "90001",
                stopName = "더미 정류장 900000001",
                grade = SalesGrade.SA,
                regionName = "더미시 더미구",
                unitPrice = BigDecimal("150000.00"),
                unitPriceSource = UnitPriceSource.STOP_PRICE,
            ),
            gradePriced to StopConfirmValue(
                stopId = gradePriced,
                standardStopId = "900000002",
                arsNo = null,
                stopName = "더미 정류장 900000002",
                grade = SalesGrade.B,
                regionName = null,
                unitPrice = BigDecimal("140000.00"),
                unitPriceSource = UnitPriceSource.GRADE_PRICE,
            ),
            unpriced to emptyValue(unpriced, "900000003", "90003"),
        )

        val values = adapter.findConfirmValues(ids, date)

        assertThat(values).isEqualTo(
            mapOf(
                stopPriced to StopConfirmValueInfo(
                    stopPriced,
                    "900000001",
                    "90001",
                    "더미 정류장 900000001",
                    "SA",
                    "더미시 더미구",
                    BigDecimal("150000.00"),
                    "STOP",
                ),
                gradePriced to StopConfirmValueInfo(
                    gradePriced,
                    "900000002",
                    null,
                    "더미 정류장 900000002",
                    "B",
                    null,
                    BigDecimal("140000.00"),
                    "GRADE",
                ),
                unpriced to StopConfirmValueInfo(unpriced, "900000003", "90003", "더미 정류장 900000003", null, null, null, null),
            ),
        )
    }

    @Test
    fun `stop에 없는 정류장은 맵에 없고 빈 입력이면 제공자를 부르지 않는다`() {
        val known = setOf(stopPriced, unpriced)
        every { stopConfirmQueryService.findConfirmValues(known, date) } returns
            mapOf(stopPriced to emptyValue(stopPriced, "900000001", "90001"))

        val values = adapter.findConfirmValues(known, date)
        val empty = adapter.findConfirmValues(emptyList(), date)

        assertThat(values.keys).containsExactly(stopPriced)
        assertThat(empty).isEmpty()
        verify(exactly = 1) { stopConfirmQueryService.findConfirmValues(any(), any()) }
    }

    @Test
    fun `제공자의 5xx는 500 00100으로 바뀐다`() {
        every { stopConfirmQueryService.findConfirmValues(ids, date) } throws ServiceException(CommonResult.SERVICE_ERROR)

        val failed = assertThrows<ServiceException> { adapter.findConfirmValues(ids, date) }

        assertThat(failed.result).isEqualTo(CommonResult.ERROR)
    }

    @Test
    fun `제공자의 4xx는 그대로 넘긴다`() {
        every { stopConfirmQueryService.findConfirmValues(ids, date) } throws BusinessException(CommonResult.VALIDATION_FAIL)

        val failed = assertThrows<BusinessException> { adapter.findConfirmValues(ids, date) }

        assertThat(failed.result).isEqualTo(CommonResult.VALIDATION_FAIL)
    }

    private fun emptyValue(
        id: UUID,
        standardStopId: String,
        arsNo: String?,
    ) = StopConfirmValue(
        stopId = id,
        standardStopId = standardStopId,
        arsNo = arsNo,
        stopName = "더미 정류장 $standardStopId",
        grade = null,
        regionName = null,
        unitPrice = null,
        unitPriceSource = null,
    )
}
