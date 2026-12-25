package com.media.bus.reservation.contract.service

import com.media.bus.common.test.CapturedLog
import com.media.bus.common.test.LogCapture
import com.media.bus.reservation.contract.dto.request.ExistingSaleRow
import com.media.bus.reservation.contract.dto.response.ExistingSaleRowResult
import com.media.bus.reservation.contract.entity.enums.ExistingSaleOutcome
import com.media.bus.reservation.slot.BookingLockPreparer
import com.media.bus.reservation.support.today
import io.github.resilience4j.bulkhead.Bulkhead
import io.github.resilience4j.bulkhead.BulkheadFullException
import io.mockk.every
import io.mockk.mockk
import org.apache.logging.log4j.Level
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import java.util.*

/** 기존 판매분 넣기가 멈춘 이유에 따라 로그 수준과 예외 객체를 나눈다 */
@DisplayName("기존 판매분 넣기의 실패 로그")
class ExistingSaleImportLogSpecTest {

    private val service = mockk<ExistingSaleService>()
    private val facade = ExistingSaleImportFacade(service, mockk<BookingLockPreparer>(relaxUnitFun = true))
    private val rows = List(3) { ExistingSaleRow(UUID.randomUUID(), "테스트 정류장 $it", today().plusDays(30)) }

    /** 가운데 줄을 저장하다 [failure]가 나게 하고, 결과를 확인한 뒤 Facade가 남긴 로그를 돌려준다 */
    private fun logsWhenMiddleFails(failure: Exception): List<CapturedLog> {
        every { service.import(any(), any()) } answers {
            ExistingSaleRowResult(firstArg<ExistingSaleRow>().stopId, ExistingSaleOutcome.CREATED, UUID.randomUUID(), false)
        }
        every { service.import(rows[1], any()) } throws failure
        val results = mutableListOf<ExistingSaleRowResult>()

        val logs = LogCapture.of(ExistingSaleImportFacade::class, Level.INFO) { results += facade.importAll(rows) }

        assertThat(results.map { it.stopId }).containsExactlyElementsOf(rows.map { it.stopId })
        assertThat(results.map { it.outcome })
            .containsExactly(ExistingSaleOutcome.CREATED, ExistingSaleOutcome.FAILED, ExistingSaleOutcome.FAILED)

        return logs
    }

    @Test
    fun `저장할 때 DB 자리가 없으면 결과는 FAILED이고 예외 객체 없는 WARN만 남긴다`() {
        val logs = logsWhenMiddleFails(BulkheadFullException.createBulkheadFullException(Bulkhead.ofDefaults("dummy")))

        assertThat(logs.map { it.level }).contains(Level.WARN).doesNotContain(Level.ERROR)
        assertThat(logs.map { it.thrown }).containsOnlyNulls()
    }

    @Test
    fun `저장할 때 다른 예외가 나면 결과는 FAILED이고 예외 객체가 든 ERROR를 남긴다`() {
        val failure = IllegalStateException("연결 끊김")

        val logs = logsWhenMiddleFails(failure)

        assertThat(logs.filter { it.level == Level.ERROR }.map { it.thrown }).isEqualTo(listOf(failure))
    }
}
