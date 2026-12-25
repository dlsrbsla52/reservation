package com.media.bus.reservation.contract.service

import com.media.bus.common.exceptions.BusinessException
import com.media.bus.common.time.SEOUL_ZONE
import com.media.bus.reservation.contract.dto.request.ExistingSaleRow
import com.media.bus.reservation.contract.dto.response.ExistingSaleRowResult
import com.media.bus.reservation.contract.entity.enums.ExistingSaleOutcome
import com.media.bus.reservation.contract.result.ContractResult
import com.media.bus.reservation.slot.BookingLockKey
import com.media.bus.reservation.slot.BookingLockPreparer
import com.media.bus.reservation.slot.StopSlot
import io.github.resilience4j.bulkhead.BulkheadFullException
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import java.time.LocalDate

/** 기존 판매분을 계약으로 넣는 Facade. 미리보기는 트랜잭션 하나, 넣기는 줄마다 트랜잭션 하나다 */
@Service
class ExistingSaleImportFacade(
    private val existingSaleService: ExistingSaleService,
    private val bookingLockPreparer: BookingLockPreparer,
) {

    private val log = LoggerFactory.getLogger(javaClass)

    /** 저장하지 않고 결과만 돌려준다. 결과는 요청 순서다 */
    fun preview(rows: List<ExistingSaleRow>): List<ExistingSaleRowResult> {
        val today = LocalDate.now(SEOUL_ZONE)
        val remaining = rows.filterNot { it.endDate.isBefore(today) }

        if (remaining.isEmpty()) return rows.map(::ended)

        val checked = existingSaleService.checkAll(remaining, today).iterator()

        return rows.map { row -> if (row.endDate.isBefore(today)) ended(row) else checked.next() }
    }

    /** 넣을 수 있는 줄만 넣는다. 예상 밖의 예외가 나면 거기서 멈추고 그 줄부터 끝까지 FAILED로 돌려준다. 앞 줄은 이미 저장돼 있다. 결과는 요청 순서다 */
    fun importAll(rows: List<ExistingSaleRow>): List<ExistingSaleRowResult> {
        val today = LocalDate.now(SEOUL_ZONE)
        val results = mutableListOf<ExistingSaleRowResult>()

        try {
            rows.forEach { row -> results += if (row.endDate.isBefore(today)) ended(row) else importOne(row, today) }
        } catch (e: BulkheadFullException) {
            log.warn(
                "[ExistingSaleImportFacade] 동시 요청 한도 초과로 기존 판매분 넣기를 멈춤: rowCount={}, done={}, stopId={}, reason={}",
                rows.size,
                results.size,
                rows[results.size].stopId,
                e.message,
            )
        } catch (e: Exception) {
            log.error(
                "[ExistingSaleImportFacade] 기존 판매분 넣기를 멈춤: rowCount={}, done={}, stopId={}",
                rows.size,
                results.size,
                rows[results.size].stopId,
                e,
            )
        }

        return results + rows.drop(results.size).map { ExistingSaleRowResult(it.stopId, ExistingSaleOutcome.FAILED, null, false) }
    }

    private fun importOne(row: ExistingSaleRow, today: LocalDate): ExistingSaleRowResult {
        bookingLockPreparer.prepare(BookingLockKey.slot(row.stopId, StopSlot.DEFAULT_NO))

        return try {
            existingSaleService.import(row, today)
        } catch (e: BusinessException) {
            if (e.result != ContractResult.CONTRACT_PERIOD_OVERLAP) throw e

            log.info("[ExistingSaleImportFacade] 저장 중 겹치는 계약이 생겨 넣지 않음: stopId={}", row.stopId)
            ExistingSaleRowResult(row.stopId, ExistingSaleOutcome.ALREADY_SOLD, null, false)
        }
    }

    private fun ended(row: ExistingSaleRow) = ExistingSaleRowResult(row.stopId, ExistingSaleOutcome.ENDED, null, false)
}
