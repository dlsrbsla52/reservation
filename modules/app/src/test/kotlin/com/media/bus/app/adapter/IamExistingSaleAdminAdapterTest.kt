package com.media.bus.app.adapter

import com.media.bus.common.exceptions.BusinessException
import com.media.bus.common.exceptions.ServiceException
import com.media.bus.common.result.type.CommonResult
import com.media.bus.iam.port.dto.reservation.ExistingSaleSlotResult
import com.media.bus.iam.port.dto.reservation.ExistingSaleSlotRow
import com.media.bus.reservation.contract.dto.request.ExistingSaleRow
import com.media.bus.reservation.contract.dto.response.ExistingSaleRowResult
import com.media.bus.reservation.contract.entity.enums.ExistingSaleOutcome
import com.media.bus.reservation.contract.result.ContractResult
import com.media.bus.reservation.contract.service.ExistingSaleImportFacade
import io.github.resilience4j.bulkhead.Bulkhead
import io.github.resilience4j.bulkhead.BulkheadFullException
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.springframework.http.HttpStatus
import java.time.LocalDate
import java.util.*

/** iam 기존 판매분 → reservation 계약 어댑터 계약 테스트 */
@DisplayName("IamExistingSaleAdminAdapter")
class IamExistingSaleAdminAdapterTest {

    private val facade = mockk<ExistingSaleImportFacade>()
    private val adapter = IamExistingSaleAdminAdapter(facade)

    private val first = ExistingSaleSlotRow(UUID.randomUUID(), "테스트 정류장 가", LocalDate.of(2027, 1, 31))
    private val second = ExistingSaleSlotRow(UUID.randomUUID(), "테스트 정류장 나", LocalDate.of(2027, 2, 28))

    @Test
    fun `넣기는 줄의 칸을 그대로 넘기고 결과의 판정을 이름 문자열로 순서대로 옮긴다`() {
        val contractId = UUID.randomUUID()
        val expectedRows = listOf(
            ExistingSaleRow(first.stopId, first.stopName, first.endDate),
            ExistingSaleRow(second.stopId, second.stopName, second.endDate),
        )
        every { facade.importAll(expectedRows) } returns listOf(
            ExistingSaleRowResult(first.stopId, ExistingSaleOutcome.CREATED, contractId, true),
            ExistingSaleRowResult(second.stopId, ExistingSaleOutcome.ALREADY_SOLD, null, false),
        )

        val results = adapter.importAll(listOf(first, second))

        assertThat(results).containsExactly(
            ExistingSaleSlotResult(first.stopId, "CREATED", contractId, true),
            ExistingSaleSlotResult(second.stopId, "ALREADY_SOLD", null, false),
        )
    }

    @Test
    fun `미리보기는 미리보기 진입점으로 넘기고 READY와 ENDED를 옮긴다`() {
        every { facade.preview(any()) } returns listOf(
            ExistingSaleRowResult(first.stopId, ExistingSaleOutcome.READY, null, false),
            ExistingSaleRowResult(second.stopId, ExistingSaleOutcome.ENDED, null, false),
        )

        val results = adapter.preview(listOf(first, second))

        assertThat(results.map { it.outcome }).containsExactly("READY", "ENDED")
        verify(exactly = 0) { facade.importAll(any()) }
    }

    @Test
    fun `빈 입력은 reservation을 부르지 않고 빈 목록이다`() {
        assertThat(adapter.preview(emptyList())).isEmpty()
        assertThat(adapter.importAll(emptyList())).isEmpty()
        verify(exactly = 0) { facade.preview(any()) }
        verify(exactly = 0) { facade.importAll(any()) }
    }

    @Test
    fun `reservation의 4xx는 그대로이고 5xx는 500 일반 오류, DB 자리 부족은 429로 바뀐다`() {
        val conflict = BusinessException(ContractResult.CONTRACT_PERIOD_OVERLAP)
        val failure = ServiceException(CommonResult.SERVICE_ERROR)
        every { facade.importAll(any()) } throws conflict andThenThrows failure andThenThrows
            BulkheadFullException.createBulkheadFullException(Bulkhead.ofDefaults("orderDatabase"))

        val passed = assertThrows<BusinessException> { adapter.importAll(listOf(first)) }
        val wrapped = assertThrows<ServiceException> { adapter.importAll(listOf(first)) }
        val throttled = assertThrows<BusinessException> { adapter.importAll(listOf(first)) }

        assertThat(passed).isSameAs(conflict)
        assertThat(wrapped.result).isEqualTo(CommonResult.ERROR)
        assertThat(wrapped.cause).isSameAs(failure)
        assertThat(throttled.result).isEqualTo(CommonResult.BULKHEAD_FULL)
        assertThat(throttled.httpStatus).isEqualTo(HttpStatus.TOO_MANY_REQUESTS)
    }
}
