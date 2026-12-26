package com.media.bus.reservation.booking.service

import com.media.bus.common.time.seoulNow
import com.media.bus.common.web.wrapper.PageResult
import com.media.bus.common.web.wrapper.PageWindow
import com.media.bus.reservation.booking.dto.BookingBoardRow
import com.media.bus.reservation.booking.dto.BookingBoardStatus
import com.media.bus.reservation.booking.repository.BookingConfirmGroupRepository
import com.media.bus.reservation.booking.repository.PartnerBookingRepository
import com.media.bus.reservation.contract.entity.ContractEntity
import com.media.bus.reservation.contract.repository.ContractRepository
import com.media.bus.reservation.reservation.dto.response.StopName
import com.media.bus.reservation.reservation.entity.ReservationEntity
import com.media.bus.reservation.reservation.entity.enums.ReservationStatus
import com.media.bus.reservation.support.lastDayKst
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.LocalDate
import java.time.OffsetDateTime
import java.util.*

/** 부킹 현황판 조회. 정류장 이름은 이 트랜잭션 밖에서 채운다 */
@Service
class BookingBoardService(
    private val partnerBookingRepository: PartnerBookingRepository,
    private val confirmGroupRepository: BookingConfirmGroupRepository,
    private val contractRepository: ContractRepository,
) {

    /** 아직 끝나지 않은 점유 계약이 있는 정류장 */
    @Transactional(readOnly = true)
    fun findContractedStopIds(): Set<UUID> = contractRepository.findStopIdsOccupiedNowOrLater(seoulNow())

    /** 지금 잡힌 예약·부킹과 아직 끝나지 않은 점유 계약을 합쳐 최신 생성순으로. 계약은 [contractStopIds]가 있으면 그 정류장만 찾는다 */
    @Transactional(readOnly = true)
    fun findBoard(
        keyword: String?,
        contractStopIds: Collection<UUID>?,
        agencyId: UUID,
        window: PageWindow,
    ): PageResult<BoardLine> {
        val now = seoulNow()
        val total = partnerBookingRepository.countBoard(keyword, now) + contractRepository.countOccupyingNowOrLater(now, contractStopIds)
        val lines = if (window.offset >= total) emptyList() else findLines(keyword, contractStopIds, agencyId, now, window)

        return PageResult(items = lines, totalCnt = total, pageRows = window.size, pageNum = window.page)
    }

    /** 두 목록에서 이 페이지의 끝까지 읽어 합친 뒤 이 페이지만 자른다. 생성 시각이 같으면 부킹이 먼저다 */
    private fun findLines(
        keyword: String?,
        contractStopIds: Collection<UUID>?,
        agencyId: UUID,
        now: OffsetDateTime,
        window: PageWindow,
    ): List<BoardLine> {
        val limit = (window.offset + window.size).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
        val bookings = partnerBookingRepository.findBoard(keyword, now, limit).map { BoardSource.Booking(it) }
        val contracts = contractRepository.findOccupyingNowOrLater(now, contractStopIds, limit).map { BoardSource.Contract(it) }
        val page = (bookings + contracts).sortedByDescending { it.createdAt.toInstant() }.drop(window.offset.toInt()).take(window.size)
        val endDates = findEndDates(page)

        return page.map { source ->
            when (source) {
                is BoardSource.Booking -> toLine(source.entity, agencyId, endDates)
                is BoardSource.Contract -> toLine(source.entity)
            }
        }
    }

    private fun findEndDates(page: List<BoardSource>): Map<UUID, LocalDate> {
        val groupIds = page.filterIsInstance<BoardSource.Booking>().mapNotNull { it.entity.currentConfirmGroupId() }.toSet()

        return confirmGroupRepository.findGroups(groupIds).mapValues { (_, group) -> group.contractEndDate }
    }

    private fun toLine(
        booking: ReservationEntity,
        agencyId: UUID,
        endDates: Map<UUID, LocalDate>,
    ) = BoardLine(
        stopId = booking.stopId,
        arsNo = booking.arsNo,
        stopName = booking.stopName,
        ours = booking.isBookedBy(agencyId),
        status = toBoardStatus(booking.status),
        adEndDate = booking.currentConfirmGroupId()?.let(endDates::get),
    )

    private fun toLine(contract: ContractEntity) = BoardLine(
        stopId = contract.stopId,
        arsNo = null,
        stopName = null,
        ours = false,
        status = BookingBoardStatus.CONTRACTED,
        adEndDate = contract.contractEndDate.lastDayKst(),
    )

    /** 되돌린 부킹에는 옛 확정 그룹이 남아 있어 확정일 때만 본다 */
    private fun ReservationEntity.currentConfirmGroupId(): UUID? = confirmGroupId.takeIf { status == ReservationStatus.CONFIRMED }

    private fun toBoardStatus(status: ReservationStatus): BookingBoardStatus = when (status) {
        ReservationStatus.CONFIRMED -> BookingBoardStatus.CONFIRMED
        ReservationStatus.APPROVED -> BookingBoardStatus.APPROVED
        else -> BookingBoardStatus.PENDING
    }

    private sealed interface BoardSource {

        val createdAt: OffsetDateTime

        data class Booking(
            val entity: ReservationEntity,
        ) : BoardSource {

            override val createdAt: OffsetDateTime get() = entity.createdAt
        }

        data class Contract(
            val entity: ContractEntity,
        ) : BoardSource {

            override val createdAt: OffsetDateTime get() = entity.createdAt
        }
    }
}

/** 정류장 이름을 채우기 전의 현황판 한 줄. 이름이 저장되지 않은 옛 예약과 계약은 stopName이 null이다 */
data class BoardLine(
    val stopId: UUID,
    val arsNo: String?,
    val stopName: String?,
    val ours: Boolean,
    val status: BookingBoardStatus,
    val adEndDate: LocalDate?,
) {

    /** 저장된 이름이 없으면 [stop]의 이름과 번호를 쓴다 */
    fun toRow(stop: StopName?) = BookingBoardRow(
        stopId = stopId,
        arsNo = if (stopName == null) arsNo ?: stop?.arsNo else arsNo,
        stopName = stopName ?: stop?.stopName.orEmpty(),
        ours = ours,
        status = status,
        adEndDate = adEndDate,
    )
}
