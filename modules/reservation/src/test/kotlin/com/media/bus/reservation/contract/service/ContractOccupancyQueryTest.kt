package com.media.bus.reservation.contract.service

import com.media.bus.reservation.contract.entity.enums.ContractStatus
import com.media.bus.reservation.contract.repository.ContractRepository
import com.media.bus.reservation.reservation.dto.response.StopInfo
import com.media.bus.reservation.slot.StopSlot
import com.media.bus.reservation.support.BookingTestEnv
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import java.time.OffsetDateTime

/** 점유 계약을 찾는 네 조회의 상태와 경계. 기간은 시작을 포함하고 끝을 포함하지 않는다 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@DisplayName("점유 계약 조회")
class ContractOccupancyQueryTest {

    private val env = BookingTestEnv.h2()
    private val repository = ContractRepository()
    private val start = OffsetDateTime.parse("2027-03-10T00:00:00+09:00")
    private val end = OffsetDateTime.parse("2027-03-20T00:00:00+09:00")

    @AfterAll
    fun tearDown() = env.close()

    @Test
    fun `기간이 겹치는 계약만 찾고 맞닿은 기간은 겹치지 않는다`() {
        val stop = contracted(ContractStatus.ACTIVE)

        assertThat(overlaps(stop, start.minusDays(5), start)).containsOnly(false)
        assertThat(overlaps(stop, start.minusDays(5), start.plusSeconds(1))).containsOnly(true)
        assertThat(overlaps(stop, start.plusDays(1), start.plusDays(2))).containsOnly(true)
        assertThat(overlaps(stop, end.minusSeconds(1), end.plusDays(5))).containsOnly(true)
        assertThat(overlaps(stop, end, end.plusDays(5))).containsOnly(false)
    }

    @Test
    fun `한 시점의 점유는 시작 일시를 포함하고 종료 일시를 포함하지 않는다`() {
        val stop = contracted(ContractStatus.ACTIVE)

        val occupied = listOf(start.minusSeconds(1), start, end.minusSeconds(1), end).map { occupiedAt(stop, it) }

        assertThat(occupied).containsExactly(false, true, true, false)
    }

    @Test
    fun `뒤에 끝나는 계약은 아직 시작하지 않은 것도 찾고 그 시각에 끝나는 것은 찾지 않는다`() {
        val stop = contracted(ContractStatus.PENDING)

        val occupied = listOf(start.minusDays(30), end.minusSeconds(1), end).map { occupiedAfter(stop, it) }

        assertThat(occupied).containsExactly(true, true, false)
    }

    @Test
    fun `대기와 활성 계약만 광고면을 차지한다`() {
        ContractStatus.entries.forEach { status ->
            val stop = contracted(status)
            val expected = status == ContractStatus.PENDING || status == ContractStatus.ACTIVE

            val found = overlaps(stop, start, end) + occupiedAt(stop, start) + occupiedAfter(stop, start)

            assertThat(found).describedAs(status.name).containsOnly(expected)
        }
    }

    @Test
    fun `다른 정류장이나 다른 광고면의 계약은 찾지 않는다`() {
        val stop = contracted(ContractStatus.ACTIVE)
        val otherSlot = (StopSlot.DEFAULT_NO + 1).toShort()

        val onOtherSlot = env.tx {
            listOf(
                repository.existsOccupyingOverlap(stop.id, otherSlot, start, end),
                repository.existsOccupyingOverlap(stop.id, otherSlot, start, start.plusSeconds(1)),
                repository.findStopIdsOccupiedAfter(listOf(stop.id), otherSlot, start).isNotEmpty(),
                repository.findStopIdsOccupiedDuring(listOf(stop.id), otherSlot, start, end).isNotEmpty(),
            )
        }

        assertThat(onOtherSlot).containsOnly(false)
        assertThat(overlaps(env.stop(), start, end)).containsOnly(false)
    }

    private fun contracted(status: ContractStatus): StopInfo = env.stop().also { env.insertContract(it, start, end, status) }

    private fun overlaps(
        stop: StopInfo,
        from: OffsetDateTime,
        to: OffsetDateTime,
    ): List<Boolean> = env.tx {
        listOf(
            repository.existsOccupyingOverlap(stop.id, StopSlot.DEFAULT_NO, from, to),
            repository.findOccupyingOverlaps(listOf(stop.id), from, to).isNotEmpty(),
            repository.findStopIdsOccupiedDuring(listOf(stop.id), StopSlot.DEFAULT_NO, from, to) == setOf(stop.id),
        )
    }

    private fun occupiedAt(stop: StopInfo, at: OffsetDateTime): Boolean =
        env.tx { repository.existsOccupyingOverlap(stop.id, StopSlot.DEFAULT_NO, at, at.plusSeconds(1)) }

    private fun occupiedAfter(stop: StopInfo, after: OffsetDateTime): Boolean =
        env.tx { repository.findStopIdsOccupiedAfter(listOf(stop.id), StopSlot.DEFAULT_NO, after) == setOf(stop.id) }
}
