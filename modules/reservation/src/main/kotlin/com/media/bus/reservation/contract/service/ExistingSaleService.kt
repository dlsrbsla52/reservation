package com.media.bus.reservation.contract.service

import com.media.bus.common.exceptions.BusinessException
import com.media.bus.common.persistence.SQLSTATE_EXCLUSION_VIOLATION
import com.media.bus.common.persistence.flushTranslating
import com.media.bus.common.time.SEOUL_ZONE
import com.media.bus.common.time.seoulNow
import com.media.bus.reservation.booking.repository.PartnerBookingRepository
import com.media.bus.reservation.contract.dto.request.ExistingSaleRow
import com.media.bus.reservation.contract.dto.response.ExistingSaleRowResult
import com.media.bus.reservation.contract.entity.ContractDetailEntity
import com.media.bus.reservation.contract.entity.ContractEntity
import com.media.bus.reservation.contract.entity.enums.ExistingSaleOutcome
import com.media.bus.reservation.contract.repository.ContractRepository
import com.media.bus.reservation.contract.result.ContractResult
import com.media.bus.reservation.slot.BookingLockKey
import com.media.bus.reservation.slot.BookingLockRepository
import com.media.bus.reservation.slot.StopSlot
import com.media.bus.reservation.support.startOfDayKst
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.LocalDate
import java.time.LocalTime
import java.time.OffsetDateTime
import java.util.*

/** 기존 판매분의 트랜잭션 경계. 기간은 넣는 날 0시부터 종료일 23:59:59까지(KST)다 */
@Service
class ExistingSaleService(
    private val contractRepository: ContractRepository,
    private val partnerBookingRepository: PartnerBookingRepository,
    private val bookingLockRepository: BookingLockRepository,
) {

    private val log = LoggerFactory.getLogger(javaClass)

    /** 저장하지 않고 겹치는 점유 계약과 지금 잡힌 예약·부킹을 한 번씩만 읽어 줄마다 판단한다. 결과는 받은 순서다 */
    @Transactional(readOnly = true)
    fun checkAll(rows: List<ExistingSaleRow>, today: LocalDate): List<ExistingSaleRowResult> {
        val latestEnd = rows.maxOfOrNull { endOf(it) } ?: return emptyList()
        val stopIds = rows.map { it.stopId }.toSet()
        val contracts = contractRepository.findOccupyingOverlaps(stopIds, today.startOfDayKst(), latestEnd)
            .filter { it.slotNo == SLOT_NO }
            .groupBy { it.stopId }
        val bookedStopIds = partnerBookingRepository.findActiveHolders(stopIds, SLOT_NO, seoulNow()).map { it.stopId }.toSet()

        return rows.map { row ->
            val end = endOf(row)
            val sold = contracts[row.stopId].orEmpty().any { it.contractStartDate.isBefore(end) }
            if (sold) alreadySold(row) else ExistingSaleRowResult(row.stopId, ExistingSaleOutcome.READY, null, row.stopId in bookedStopIds)
        }
    }

    /** 정류장 잠금을 기다려 잡은 뒤 겹침과 부킹을 보고 계약을 넣는다. 잠금 행은 Facade가 먼저 만든다 */
    @Transactional
    fun import(row: ExistingSaleRow, today: LocalDate): ExistingSaleRowResult {
        bookingLockRepository.lock(BookingLockKey.slot(row.stopId, SLOT_NO))
        val start = today.startOfDayKst()
        val end = endOf(row)

        if (contractRepository.existsOccupyingOverlap(row.stopId, SLOT_NO, start, end)) return alreadySold(row)

        val hasActiveBooking = hasActiveBooking(row.stopId)
        val contract = ContractEntity.createExistingSale(row.stopId, SLOT_NO, CONTRACT_NAME_PREFIX + row.stopName, start, end)
        ContractDetailEntity.createExistingSale(contract, seoulNow())
        flushTranslating(SQLSTATE_EXCLUSION_VIOLATION) { BusinessException(ContractResult.CONTRACT_PERIOD_OVERLAP) }

        log.info(
            "[ExistingSaleService] 기존 판매분 저장: contractId={}, stopId={}, endDate={}, hasActiveBooking={}",
            contract.id.value,
            row.stopId,
            row.endDate,
            hasActiveBooking,
        )

        return ExistingSaleRowResult(row.stopId, ExistingSaleOutcome.CREATED, contract.id.value, hasActiveBooking)
    }

    private fun hasActiveBooking(stopId: UUID): Boolean =
        partnerBookingRepository.findActiveHolders(listOf(stopId), SLOT_NO, seoulNow()).isNotEmpty()

    private fun alreadySold(row: ExistingSaleRow) = ExistingSaleRowResult(row.stopId, ExistingSaleOutcome.ALREADY_SOLD, null, false)

    private fun endOf(row: ExistingSaleRow): OffsetDateTime = row.endDate.atTime(LAST_SECOND).atZone(SEOUL_ZONE).toOffsetDateTime()

    private companion object {

        const val SLOT_NO = StopSlot.DEFAULT_NO
        const val CONTRACT_NAME_PREFIX = "기존 판매분 — "
        val LAST_SECOND: LocalTime = LocalTime.of(23, 59, 59)
    }
}
