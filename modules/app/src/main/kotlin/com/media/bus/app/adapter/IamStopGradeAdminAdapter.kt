package com.media.bus.app.adapter

import com.media.bus.common.web.wrapper.PageResult
import com.media.bus.iam.port.StopGradeAdminPort
import com.media.bus.iam.port.dto.stop.GradeActivateResponse
import com.media.bus.iam.port.dto.stop.GradeBlockingError
import com.media.bus.iam.port.dto.stop.GradeCandidateInfo
import com.media.bus.iam.port.dto.stop.GradePrice
import com.media.bus.iam.port.dto.stop.GradeReport
import com.media.bus.iam.port.dto.stop.GradeStopIssue
import com.media.bus.iam.port.dto.stop.GradeTable
import com.media.bus.iam.port.dto.stop.GradeTableRow
import com.media.bus.iam.port.dto.stop.GradeTableRowsResponse
import com.media.bus.iam.port.dto.stop.ManagedStop
import com.media.bus.iam.port.dto.stop.RouteFileImportResponse
import com.media.bus.iam.port.dto.stop.RouteFileRejectedRow
import com.media.bus.iam.port.dto.stop.RouteFileStopRow
import com.media.bus.stop.grade.dto.GradePriceView
import com.media.bus.stop.grade.dto.GradeTableView
import com.media.bus.stop.grade.entity.enums.SalesGrade
import com.media.bus.stop.grade.service.GradePriceService
import com.media.bus.stop.grade.service.ManagedStopQueryService
import com.media.bus.stop.grade.service.RouteFileImportService
import com.media.bus.stop.grade.service.StopGradeService
import org.springframework.stereotype.Component
import java.math.BigDecimal
import java.time.LocalDate
import java.util.*
import com.media.bus.stop.grade.dto.GradeBlockingError as StopGradeBlockingError
import com.media.bus.stop.grade.dto.GradeStopIssue as StopGradeStopIssue
import com.media.bus.stop.grade.dto.GradeTableRow as StopGradeTableRow
import com.media.bus.stop.grade.dto.RouteFileStopRow as StopRouteFileStopRow

/** iam 관리자 기능 → stop 등급표·관리 대상 정류장 어댑터 */
@Component
class IamStopGradeAdminAdapter(
    private val routeFileImportService: RouteFileImportService,
    private val stopGradeService: StopGradeService,
    private val managedStopQueryService: ManagedStopQueryService,
    private val gradePriceService: GradePriceService,
) : StopGradeAdminPort {

    override fun importRouteFileStops(rows: List<RouteFileStopRow>, adminId: UUID): RouteFileImportResponse = callProvider {
        val result = routeFileImportService.importStops(
            rows.map { StopRouteFileStopRow(it.stopId, it.arsNo, it.stopName, it.xCrd, it.yCrd) },
            adminId,
        )
        RouteFileImportResponse(
            insertedCount = result.insertedCount,
            existingCount = result.existingCount,
            rejectedCount = result.rejected.size,
            rejected = result.rejected.map { RouteFileRejectedRow(it.stopId, it.reason.name) },
        )
    }

    override fun getGradeTables(): List<GradeTable> = callProvider { stopGradeService.findAll().map(::toTable) }

    override fun createGradeTable(
        baseDate: LocalDate,
        declaredCount: Int,
        memo: String?,
        adminId: UUID,
    ): GradeTable = callProvider { toTable(stopGradeService.create(baseDate, declaredCount, memo, adminId)) }

    override fun appendGradeRows(tableId: UUID, rows: List<GradeTableRow>): GradeTableRowsResponse = callProvider {
        val result = stopGradeService.appendRows(tableId, rows.map { StopGradeTableRow(it.lineNo, it.stopId, it.arsNo, it.stopName, it.grade) })
        GradeTableRowsResponse(result.receivedCount, result.rowCount)
    }

    override fun getGradeReport(tableId: UUID): GradeReport = callProvider {
        val report = stopGradeService.report(tableId)
        GradeReport(
            table = toTable(report.table),
            countsByGrade = report.countsByGrade.mapKeys { it.key.name },
            blockingErrorCount = report.blockingErrorCount,
            blockingErrors = report.blockingErrors.map(::toError),
            missingCount = report.missingCount,
            missingStops = report.missingStops.map(::toIssue),
            codeMismatchCount = report.codeMismatchCount,
            codeMismatches = report.codeMismatches.map(::toIssue),
            nameDifferenceCount = report.nameDifferenceCount,
            nameDifferences = report.nameDifferences.map(::toIssue),
            canActivate = report.canActivate,
        )
    }

    override fun activateGradeTable(tableId: UUID, adminId: UUID): GradeActivateResponse = callProvider {
        val result = stopGradeService.activate(tableId, adminId)
        GradeActivateResponse(result.registeredCount, result.unregisteredCount)
    }

    override fun deleteGradeTable(tableId: UUID): GradeTable = callProvider { toTable(stopGradeService.delete(tableId)) }

    override fun getManagedStops(
        keyword: String?,
        grade: String?,
        page: Int,
        size: Int,
    ): PageResult<ManagedStop> = callProvider {
        managedStopQueryService.findPage(keyword, parseOptionalCode(grade, SalesGrade::fromName), page, size).map {
            ManagedStop(
                stopId = it.stopId,
                standardStopId = it.standardStopId,
                arsNo = it.arsNo,
                stopName = it.stopName,
                grade = it.grade?.name,
                status = it.status.name,
                regionName = it.regionName,
            )
        }
    }

    override fun findGradeCandidates(arsNos: Collection<String>): Map<String, List<GradeCandidateInfo>> {
        if (arsNos.isEmpty()) return emptyMap()

        return callProvider {
            managedStopQueryService.findGradeCandidates(arsNos).mapValues { (_, candidates) ->
                candidates.map { GradeCandidateInfo(it.standardStopId, it.arsNo, it.stopName, it.stopId) }
            }
        }
    }

    override fun getGradePrices(): List<GradePrice> = callProvider { gradePriceService.findAll().map(::toPrice) }

    override fun createGradePrice(
        grade: String,
        effectiveFrom: LocalDate,
        monthlyPrice: BigDecimal,
        adminId: UUID,
    ): GradePrice = callProvider {
        toPrice(gradePriceService.create(parseCode(grade, SalesGrade::fromName), effectiveFrom, monthlyPrice, adminId))
    }

    override fun deleteGradePrice(id: UUID): GradePrice = callProvider { toPrice(gradePriceService.delete(id)) }

    private fun toTable(table: GradeTableView) = GradeTable(
        id = table.id,
        baseDate = table.baseDate,
        status = table.status.name,
        declaredCount = table.declaredCount,
        rowCount = table.rowCount,
        memo = table.memo,
        createdAt = table.createdAt,
        activatedAt = table.activatedAt,
    )

    private fun toPrice(price: GradePriceView) = GradePrice(
        id = price.id,
        grade = price.grade.name,
        effectiveFrom = price.effectiveFrom,
        monthlyPrice = price.monthlyPrice,
        state = price.state.name,
        createdBy = price.createdBy,
        createdAt = price.createdAt,
    )

    private fun toError(error: StopGradeBlockingError) = GradeBlockingError(
        type = error.type.name,
        lineNo = error.lineNo,
        stopId = error.stopId,
        arsNo = error.arsNo,
        stopName = error.stopName,
        message = error.message,
    )

    private fun toIssue(issue: StopGradeStopIssue) = GradeStopIssue(
        stopId = issue.stopId,
        arsNo = issue.arsNo,
        stopName = issue.stopName,
        currentArsNo = issue.currentArsNo,
        currentStopName = issue.currentStopName,
    )
}
