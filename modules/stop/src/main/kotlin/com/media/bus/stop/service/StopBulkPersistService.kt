package com.media.bus.stop.service

import com.media.bus.stop.dto.external.SeoulBusStopRow
import com.media.bus.stop.entity.StopEntity
import com.media.bus.stop.entity.StopTable
import com.media.bus.stop.entity.enums.ChangeSource
import com.media.bus.stop.support.Coordinate
import com.media.bus.stop.support.StopIdentity
import org.jetbrains.exposed.v1.core.inList
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

/** 페이지 단위 정류소 배치 저장 전담 서비스 */
@Service
class StopBulkPersistService {

    private val log = LoggerFactory.getLogger(javaClass)

    /** 페이지 단위 행(row) 목록을 조회·저장·갱신한다. 부르는 쪽이 트랜잭션 없이 페이지를 돌므로 페이지마다 따로 커밋된다. */
    @Transactional
    fun persistPage(rows: List<SeoulBusStopRow>): StopPagePersistResult {
        val stopIds = rows.map { it.stopsNo }
        val existingMap = StopEntity.find { StopTable.stopId inList stopIds }
            .associateBy { it.stopId }

        var savedCount = 0
        var updatedCount = 0
        var skippedCount = 0
        var failedCount = 0

        for (row in rows) {
            if (!hasStandardStopId(row) || !hasValidCoordinate(row)) {
                failedCount++
                continue
            }

            warnIfArsNoDropped(row)

            val existing = existingMap[row.stopsNo]

            if (existing == null) {
                StopEntity.createFromPublicApi(row)
                savedCount++
            } else {
                if (existing.applyUpdate(row, ChangeSource.SYSTEM) != null) {
                    updatedCount++
                } else {
                    skippedCount++
                }
            }
        }

        return StopPagePersistResult(savedCount, updatedCount, skippedCount, failedCount)
    }

    /** `STOPS_NO`가 9자리 표준 정류소 ID가 아니면 사유를 로그로 남기고 false를 반환한다. */
    private fun hasStandardStopId(row: SeoulBusStopRow): Boolean {
        if (StopIdentity.isStandardStopId(row.stopsNo)) return true

        log.warn(
            "표준 정류소 ID 형식이 아니어서 정류소 등록을 건너뜁니다 — stopsNo={}, nodeId={}, stopName={}",
            row.stopsNo,
            row.nodeId,
            row.stopsName,
        )

        return false
    }

    /** `NODE_ID`가 비어 있지 않은데 5자리 정류장 번호가 아니면 정류장 번호를 비우고 등록한다는 경고를 남긴다. */
    private fun warnIfArsNoDropped(row: SeoulBusStopRow) {
        if (row.nodeId.isBlank() || row.arsNoOrNull() != null) return

        log.warn(
            "정류장 번호(ARS) 형식이 아니어서 정류장 번호를 비우고 등록합니다 — stopsNo={}, nodeId={}, stopName={}",
            row.stopsNo,
            row.nodeId,
            row.stopsName,
        )
    }

    /** 좌표가 유효하지 않으면 사유를 로그로 남기고 false를 반환한다. */
    private fun hasValidCoordinate(row: SeoulBusStopRow): Boolean {
        val validX = Coordinate.parseOrNullLongitude(row.xCrd) != null
        val validY = Coordinate.parseOrNullLatitude(row.yCrd) != null
        if (validX && validY) return true

        log.warn(
            "좌표 불량으로 정류소 등록을 건너뜁니다 — stopId={}, stopName={}, xCrd={}, yCrd={}",
            row.stopsNo,
            row.stopsName,
            row.xCrd,
            row.yCrd,
        )

        return false
    }
}

/** 페이지 단위 적재 결과 */
data class StopPagePersistResult(
    val saved: Int,
    val updated: Int,
    val skipped: Int,
    val failed: Int,
)
