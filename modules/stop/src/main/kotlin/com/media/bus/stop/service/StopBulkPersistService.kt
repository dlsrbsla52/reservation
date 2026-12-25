package com.media.bus.stop.service

import com.media.bus.stop.dto.external.SeoulBusStopRow
import com.media.bus.stop.entity.StopEntity
import com.media.bus.stop.entity.enums.ChangeSource
import com.media.bus.stop.repository.StopRepository
import com.media.bus.stop.support.ClassifiedRow
import com.media.bus.stop.support.PublicApiRejectReason
import com.media.bus.stop.support.PublicApiStopClassifier
import com.media.bus.stop.support.toLogLine
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

/** 페이지 단위 정류소 배치 저장 전담 서비스 */
@Service
class StopBulkPersistService(
    private val stopRepository: StopRepository,
) {

    private val log = LoggerFactory.getLogger(javaClass)

    /** 페이지 단위 행(row) 목록을 조회·저장·갱신한다. 부르는 쪽이 트랜잭션 없이 페이지를 돌므로 페이지마다 따로 커밋된다. */
    @Transactional
    fun persistPage(rows: List<SeoulBusStopRow>): StopPagePersistResult {
        val classified = PublicApiStopClassifier.classifyPage(rows)
        val accepted = classified.filterIsInstance<ClassifiedRow.Accepted>()
        val rejected = classified.filterIsInstance<ClassifiedRow.Rejected>()
        val existingByStopId = stopRepository.findByStopIdIn(accepted.map { it.stop.stopId }).associateBy { it.stopId }

        var savedCount = 0
        var updatedCount = 0
        var skippedCount = 0

        for (row in accepted) {
            warnIfArsNoDropped(row)

            val existing = existingByStopId[row.stop.stopId]

            if (existing == null) {
                StopEntity.createFromPublicApi(row.stop)
                savedCount++
            } else if (existing.applyUpdate(row.stop, ChangeSource.SYSTEM) != null) {
                updatedCount++
            } else {
                skippedCount++
            }
        }

        warnRejectedSummary(rejected)

        return StopPagePersistResult(savedCount, updatedCount, skippedCount, rejected.size, firstStopsNoByUnknownType(rejected))
    }

    /** `NODE_ID`가 비어 있지 않은데 5자리 정류장 번호가 아니면 정류장 번호를 비우고 등록한다는 경고를 남긴다. */
    private fun warnIfArsNoDropped(row: ClassifiedRow.Accepted) {
        if (row.droppedNodeId == null) return

        log.warn(
            "정류장 번호(ARS) 형식이 아니어서 정류장 번호를 비우고 등록합니다 — stopsNo={}, nodeId={}, stopName={}",
            row.stop.stopId,
            toLogLine(row.droppedNodeId),
            toLogLine(row.stop.stopName),
        )
    }

    /** 거부한 행을 이유마다 건수와 앞쪽 정류소 ID로 한 줄씩 남긴다. 모르는 유형은 적재 전체에서 유형마다 한 번만 남기므로 뺀다. */
    private fun warnRejectedSummary(rejected: List<ClassifiedRow.Rejected>) {
        rejected.filter { it.reason != PublicApiRejectReason.UNKNOWN_STOP_TYPE }.groupBy { it.reason }.forEach { (reason, rows) ->
            log.warn(
                "공공 API 정류소 행을 거부했습니다 — 이유: {}, {}건, stopsNo(앞 {}건까지)={}",
                reason.displayName,
                rows.size,
                MAX_LOGGED_STOPS,
                rows.take(MAX_LOGGED_STOPS).map { toLogLine(it.stopsNo) },
            )
        }
    }

    /** 모르는 유형마다 그 유형으로 온 첫 정류소 ID를 모은다. */
    private fun firstStopsNoByUnknownType(rejected: List<ClassifiedRow.Rejected>): Map<String, String> = buildMap {
        rejected.forEach { row -> row.unknownType?.let { putIfAbsent(it, row.stopsNo) } }
    }

    private companion object {

        const val MAX_LOGGED_STOPS = 20
    }
}

/** 페이지 단위 적재 결과. unknownTypes는 모르는 유형 값과 그 유형으로 온 첫 정류소 ID다 */
data class StopPagePersistResult(
    val saved: Int,
    val updated: Int,
    val skipped: Int,
    val failed: Int,
    val unknownTypes: Map<String, String> = emptyMap(),
) {

    /** 건수를 더하고, 같은 모르는 유형은 먼저 나온 정류소 ID를 남긴다. */
    operator fun plus(other: StopPagePersistResult): StopPagePersistResult = StopPagePersistResult(
        saved = saved + other.saved,
        updated = updated + other.updated,
        skipped = skipped + other.skipped,
        failed = failed + other.failed,
        unknownTypes = other.unknownTypes + unknownTypes,
    )

    /** 처리한 행 수. 네 건수의 합이다. */
    fun total(): Int = saved + updated + skipped + failed
}
