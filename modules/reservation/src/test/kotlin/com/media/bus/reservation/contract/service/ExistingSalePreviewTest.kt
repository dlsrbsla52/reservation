package com.media.bus.reservation.contract.service

import com.media.bus.common.time.SEOUL_ZONE
import com.media.bus.reservation.booking.repository.PartnerBookingRepository
import com.media.bus.reservation.contract.dto.request.ExistingSaleRow
import com.media.bus.reservation.contract.entity.ContractEntity
import com.media.bus.reservation.contract.entity.enums.ExistingSaleOutcome
import com.media.bus.reservation.contract.repository.ContractRepository
import com.media.bus.reservation.slot.BookingLockPreparer
import com.media.bus.reservation.slot.BookingLockRepository
import com.media.bus.reservation.slot.StopSlot
import com.media.bus.reservation.support.startOfDayKst
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.util.*

/** 미리보기가 한 번씩만 읽고 줄마다 비교하는 규칙. 저장된 데이터로 보는 결과는 ExistingSaleImportSpecTest가 본다 */
@DisplayName("기존 판매분 미리보기")
class ExistingSalePreviewTest {

    private val contractRepository = mockk<ContractRepository>()
    private val partnerBookingRepository = mockk<PartnerBookingRepository>()
    private val service = ExistingSaleService(contractRepository, partnerBookingRepository, mockk<BookingLockRepository>())
    private val facade = ExistingSaleImportFacade(service, mockk<BookingLockPreparer>())
    private val today = LocalDate.now(SEOUL_ZONE)
    private val stopId = UUID.randomUUID()

    @Test
    fun `계약과 선점을 한 번씩만 읽고 같은 정류장이라도 줄마다 종료일로 겹침을 가린다`() {
        val other = UUID.randomUUID()
        val rows = listOf(row(stopId, 20), row(other, 5), row(stopId, 10))
        givenContracts(contract(stopId, today.plusDays(15).startOfDayKst()))

        val results = service.checkAll(rows, today)

        assertThat(results.map { it.stopId }).containsExactly(stopId, other, stopId)
        assertThat(results.map { it.outcome })
            .containsExactly(ExistingSaleOutcome.ALREADY_SOLD, ExistingSaleOutcome.READY, ExistingSaleOutcome.READY)
        verify(exactly = 1) {
            contractRepository.findOccupyingOverlaps(setOf(stopId, other), today.startOfDayKst(), lastSecondOf(today.plusDays(20)))
        }
        verify(exactly = 1) { partnerBookingRepository.findActiveHolders(any(), any(), any()) }
    }

    @Test
    fun `판매분이 끝나는 시각에 시작하는 계약은 시간대 표기가 달라도 겹치지 않는다`() {
        val startsAtEnd = lastSecondOf(today.plusDays(10)).withOffsetSameInstant(ZoneOffset.UTC)
        givenContracts(contract(stopId, startsAtEnd))

        val results = service.checkAll(listOf(row(stopId, 10), row(stopId, 11)), today)

        assertThat(results.map { it.outcome }).containsExactly(ExistingSaleOutcome.READY, ExistingSaleOutcome.ALREADY_SOLD)
    }

    @Test
    fun `다른 광고면의 계약은 겹치지 않는다`() {
        givenContracts(contract(stopId, today.startOfDayKst(), (StopSlot.DEFAULT_NO + 1).toShort()))

        val results = service.checkAll(listOf(row(stopId, 10)), today)

        assertThat(results.single().outcome).isEqualTo(ExistingSaleOutcome.READY)
    }

    @Test
    fun `끝난 줄은 제자리에 ENDED로 두고 나머지만 확인한다`() {
        val other = UUID.randomUUID()
        givenContracts(contract(other, today.startOfDayKst()))

        val results = facade.preview(listOf(row(stopId, -1), row(other, 3), row(stopId, -2), row(stopId, 3)))

        assertThat(results.map { it.stopId }).containsExactly(stopId, other, stopId, stopId)
        assertThat(results.map { it.outcome }).containsExactly(
            ExistingSaleOutcome.ENDED,
            ExistingSaleOutcome.ALREADY_SOLD,
            ExistingSaleOutcome.ENDED,
            ExistingSaleOutcome.READY,
        )
    }

    @Test
    fun `확인할 줄이 없으면 조회하지 않는다`() {
        val ended = facade.preview(listOf(row(stopId, -1)))

        assertThat(ended.map { it.outcome }).containsExactly(ExistingSaleOutcome.ENDED)
        assertThat(facade.preview(emptyList())).isEmpty()
        assertThat(service.checkAll(emptyList(), today)).isEmpty()
        verify(exactly = 0) { contractRepository.findOccupyingOverlaps(any(), any(), any()) }
        verify(exactly = 0) { partnerBookingRepository.findActiveHolders(any(), any(), any()) }
    }

    private fun givenContracts(vararg contracts: ContractEntity) {
        every { contractRepository.findOccupyingOverlaps(any(), any(), any()) } returns contracts.toList()
        every { partnerBookingRepository.findActiveHolders(any(), any(), any()) } returns emptyList()
    }

    private fun contract(
        stopId: UUID,
        start: OffsetDateTime,
        slotNo: Short = StopSlot.DEFAULT_NO,
    ): ContractEntity {
        val contract = mockk<ContractEntity>()
        every { contract.stopId } returns stopId
        every { contract.slotNo } returns slotNo
        every { contract.contractStartDate } returns start

        return contract
    }

    private fun row(stopId: UUID, daysLeft: Long) = ExistingSaleRow(stopId, "테스트 정류장", today.plusDays(daysLeft))

    private fun lastSecondOf(date: LocalDate): OffsetDateTime = date.plusDays(1).startOfDayKst().minusSeconds(1)
}
