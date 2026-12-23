package com.media.bus.stop.grade.service

import com.media.bus.common.exceptions.BusinessException
import com.media.bus.stop.entity.StopEntity
import com.media.bus.stop.grade.dto.RouteFileImportResult
import com.media.bus.stop.grade.dto.RouteFileRejectedRow
import com.media.bus.stop.grade.dto.RouteFileStopRow
import com.media.bus.stop.grade.entity.enums.RouteFileRejectReason
import com.media.bus.stop.repository.StopRepository
import com.media.bus.stop.result.StopResult
import com.media.bus.stop.support.Coordinate
import com.media.bus.stop.support.StopIdentity
import com.media.bus.stop.support.StopName
import org.jetbrains.exposed.v1.dao.flushCache
import org.jetbrains.exposed.v1.exceptions.ExposedSQLException
import org.jetbrains.exposed.v1.jdbc.transactions.TransactionManager
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.math.BigDecimal
import java.sql.SQLException
import java.util.*

/** 노선정류소 파일에서 DB에 없는 정류장만 넣는 서비스 */
@Service
class RouteFileImportService(
    private val stopRepository: StopRepository,
) {

    private val log = LoggerFactory.getLogger(javaClass)

    /** 줄이 없거나 1,000줄을 넘으면 S0026, 같은 정류장을 넣는 다른 요청과 겹치면 S0027이고, 형식이 다른 줄은 이유와 함께 돌려준다 */
    @Transactional
    fun importStops(rows: List<RouteFileStopRow>, adminId: UUID): RouteFileImportResult {
        if (rows.isEmpty() || rows.size > MAX_ROWS) throw BusinessException(StopResult.INVALID_IMPORT_ROW_COUNT)

        val rejected = mutableListOf<RouteFileRejectedRow>()
        val valid = linkedMapOf<String, ValidRow>()
        rows.forEach { row ->
            when (val checked = check(row)) {
                is Checked.Accepted -> valid.putIfAbsent(checked.row.stopId, checked.row)
                is Checked.Rejected -> rejected += RouteFileRejectedRow(row.stopId, checked.reason)
            }
        }

        val existing = stopRepository.findKeysByStopIds(valid.keys).keys
        val toInsert = valid.values.filter { it.stopId !in existing }
        toInsert.forEach { StopEntity.createFromRouteFile(it.stopId, it.stopName, it.arsNo, it.x, it.y, adminId) }
        flushNewStops(toInsert.size)

        log.info("[RouteFileImport] 노선정류소 넣기: inserted={}, existing={}, rejected={}", toInsert.size, existing.size, rejected.size)

        return RouteFileImportResult(insertedCount = toInsert.size, existingCount = existing.size, rejected = rejected)
    }

    /** 있는지 본 뒤 저장하기 전에 다른 요청이 같은 정류장을 먼저 저장했으면 다시 올리라고 알린다 */
    private fun flushNewStops(count: Int) {
        try {
            TransactionManager.current().flushCache()
        } catch (e: ExposedSQLException) {
            if (!isUniqueViolation(e)) throw e
            log.warn("[RouteFileImport] 다른 요청과 겹쳐 노선정류소 넣기 거절: toInsert={}", count)
            throw BusinessException(StopResult.ROUTE_FILE_IMPORT_CONFLICT)
        }
    }

    private fun isUniqueViolation(error: ExposedSQLException): Boolean =
        generateSequence<Throwable>(error) { it.cause }.filterIsInstance<SQLException>().any { it.sqlState == UNIQUE_VIOLATION }

    private fun check(row: RouteFileStopRow): Checked {
        val stopId = row.stopId?.trim()?.takeIf { StopIdentity.isStandardStopId(it) }
            ?: return Checked.Rejected(RouteFileRejectReason.INVALID_STOP_ID)
        val rawArsNo = row.arsNo
        val arsNo = if (rawArsNo ==
            null
        ) null else StopIdentity.normalizeGradeArsNo(rawArsNo) ?: return Checked.Rejected(RouteFileRejectReason.INVALID_ARS_NO)
        val name = row.stopName?.let(StopName::normalize)?.takeIf { it.isNotEmpty() && it.length <= MAX_NAME_LENGTH }
            ?: return Checked.Rejected(RouteFileRejectReason.INVALID_NAME)
        val x = Coordinate.parseOrNullLongitude(row.xCrd)
        val y = Coordinate.parseOrNullLatitude(row.yCrd)
        if (x == null || y == null) return Checked.Rejected(RouteFileRejectReason.INVALID_COORDINATE)

        return Checked.Accepted(ValidRow(stopId, arsNo, name, x, y))
    }

    private class ValidRow(
        val stopId: String,
        val arsNo: String?,
        val stopName: String,
        val x: BigDecimal,
        val y: BigDecimal,
    )

    private sealed interface Checked {

        class Accepted(
            val row: ValidRow,
        ) : Checked

        class Rejected(
            val reason: RouteFileRejectReason,
        ) : Checked
    }

    private companion object {

        const val MAX_ROWS = 1_000
        const val MAX_NAME_LENGTH = 50
        const val UNIQUE_VIOLATION = "23505"
    }
}
