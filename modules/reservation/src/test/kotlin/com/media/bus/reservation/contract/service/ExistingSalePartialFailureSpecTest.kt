package com.media.bus.reservation.contract.service

import com.media.bus.reservation.contract.dto.request.ExistingSaleRow
import com.media.bus.reservation.contract.dto.response.ExistingSaleRowResult
import com.media.bus.reservation.contract.entity.enums.ExistingSaleOutcome
import com.media.bus.reservation.slot.BookingLockKey
import com.media.bus.reservation.slot.BookingLockPreparer
import com.media.bus.reservation.slot.StopSlot
import com.media.bus.reservation.support.*
import io.mockk.every
import io.mockk.mockk
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.junit.jupiter.api.Timeout
import java.util.*

/** 기존 판매분을 넣다가 예상 밖의 실패가 나면 앞 결과를 지키고 그 줄부터 멈춘다. 미리보기는 줄마다 자기 종료일로 본다 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@Timeout(60)
@DisplayName("기존 판매분 넣기의 부분 실패")
class ExistingSalePartialFailureSpecTest {

    private val env = BookingTestEnv.h2()
    private val endDate = today().plusDays(30)

    @AfterAll
    fun tearDown() = env.close()

    /** 정류장 이름이 길어 계약명 칸(300자)을 넘는 줄 */
    private fun failingRow(): ExistingSaleRow = env.row(env.stop(name = "가".repeat(301)), endDate)

    private fun assertFailedRow(result: ExistingSaleRowResult) {
        assertThat(result.outcome).isEqualTo(ExistingSaleOutcome.FAILED)
        assertThat(result.contractId).isNull()
        assertThat(result.hasActiveBooking).isFalse()
    }

    @Test
    fun `예상 밖으로 실패한 줄부터 끝까지 FAILED이고 앞 줄의 계약은 저장돼 있다`() {
        val first = env.stop()
        val third = env.stop()
        val ended = env.stop()
        val rows = listOf(env.row(first, endDate), failingRow(), env.row(third, endDate), env.row(ended, today().minusDays(1)))

        val results = env.existingSales.importAll(rows)

        assertThat(results.map { it.stopId }).containsExactlyElementsOf(rows.map { it.stopId })
        assertThat(results.map { it.outcome }).containsExactly(
            ExistingSaleOutcome.CREATED,
            ExistingSaleOutcome.FAILED,
            ExistingSaleOutcome.FAILED,
            ExistingSaleOutcome.FAILED,
        )
        results.drop(1).forEach(::assertFailedRow)
        assertThat(env.contractsOn(first).single().id).isEqualTo(results.first().contractId)
        assertThat(env.contractsOn(third)).isEmpty()
    }

    @Test
    fun `실패하기 전에 나온 ALREADY_SOLD와 ENDED는 그대로이고 뒤의 정상 줄을 막지 않는다`() {
        val sold = env.stop().also { env.insertContract(it, today().kst(), endDate.plusDays(1).kst()) }
        val ended = env.stop()
        val normal = env.stop()
        val last = env.stop()

        val results = env.existingSales.importAll(
            listOf(
                env.row(sold, endDate),
                env.row(ended, today().minusDays(1)),
                env.row(normal, endDate),
                failingRow(),
                env.row(last, endDate),
            ),
        )

        assertThat(results.map { it.outcome }).containsExactly(
            ExistingSaleOutcome.ALREADY_SOLD,
            ExistingSaleOutcome.ENDED,
            ExistingSaleOutcome.CREATED,
            ExistingSaleOutcome.FAILED,
            ExistingSaleOutcome.FAILED,
        )
        assertThat(env.contractsOn(normal)).hasSize(1)
        assertThat(env.contractsOn(last)).isEmpty()
    }

    @Test
    fun `실패한 줄을 고쳐 전체를 다시 넣으면 이미 넣은 줄은 ALREADY_SOLD이고 나머지는 CREATED다`() {
        val failing = failingRow()
        val rows = listOf(env.row(env.stop(), endDate), failing, env.row(env.stop(), endDate))
        val first = env.existingSales.importAll(rows)

        val second = env.existingSales.importAll(rows.map { if (it == failing) it.copy(stopName = "고친 정류장") else it })

        assertThat(first.map { it.outcome })
            .containsExactly(ExistingSaleOutcome.CREATED, ExistingSaleOutcome.FAILED, ExistingSaleOutcome.FAILED)
        assertThat(second.map { it.outcome })
            .containsExactly(ExistingSaleOutcome.ALREADY_SOLD, ExistingSaleOutcome.CREATED, ExistingSaleOutcome.CREATED)
    }

    @Test
    fun `잠금 행을 만들다 실패해도 예외 없이 그 줄부터 끝까지 FAILED다`() {
        val service = mockk<ExistingSaleService>()
        val preparer = mockk<BookingLockPreparer>(relaxUnitFun = true)
        val rows = List(3) { ExistingSaleRow(UUID.randomUUID(), "테스트 정류장 $it", endDate) }
        every { service.import(any(), any()) } answers {
            ExistingSaleRowResult(firstArg<ExistingSaleRow>().stopId, ExistingSaleOutcome.CREATED, UUID.randomUUID(), false)
        }
        every { preparer.prepare(BookingLockKey.slot(rows[1].stopId, StopSlot.DEFAULT_NO)) } throws IllegalStateException("연결 끊김")

        val results = ExistingSaleImportFacade(service, preparer).importAll(rows)

        assertThat(results.map { it.stopId }).containsExactlyElementsOf(rows.map { it.stopId })
        assertThat(results.first().outcome).isEqualTo(ExistingSaleOutcome.CREATED)
        assertThat(results).hasSize(3)
        results.drop(1).forEach(::assertFailedRow)
    }

    @Test
    fun `미리보기는 줄마다 자기 종료일로 겹침을 보고 요청 순서로 돌려주며 아무것도 저장하지 않는다`() {
        val overlapping = env.stop()
        val ended = env.stop()
        val before = env.stop()
        listOf(overlapping, before).forEach { env.insertContract(it, today().plusDays(20).kst(), today().plusDays(50).kst()) }
        val stops = listOf(overlapping, ended, before)
        val saved = stops.map { env.contractsOn(it) }

        val results = env.existingSales.preview(
            listOf(
                env.row(overlapping, today().plusDays(30)),
                env.row(ended, today().minusDays(1)),
                env.row(before, today().plusDays(10)),
            ),
        )

        assertThat(results.map { it.stopId }).containsExactlyElementsOf(stops.map { it.id })
        assertThat(results.map { it.outcome })
            .containsExactly(ExistingSaleOutcome.ALREADY_SOLD, ExistingSaleOutcome.ENDED, ExistingSaleOutcome.READY)
        assertThat(results.map { it.contractId }).containsOnlyNulls()
        assertThat(stops.map { env.contractsOn(it) }).isEqualTo(saved)
    }
}
