package com.media.bus.iam.admin.facade

import com.media.bus.common.web.wrapper.PageResult
import com.media.bus.iam.admin.dto.CreateGradeTableRequest
import com.media.bus.iam.audit.AuditAction
import com.media.bus.iam.audit.AuditTargetType
import com.media.bus.iam.audit.service.AuditLogService
import com.media.bus.iam.port.StopGradeAdminPort
import com.media.bus.iam.port.dto.stop.GradeActivateResponse
import com.media.bus.iam.port.dto.stop.GradeReport
import com.media.bus.iam.port.dto.stop.GradeTable
import com.media.bus.iam.port.dto.stop.GradeTableRow
import com.media.bus.iam.port.dto.stop.GradeTableRowsResponse
import com.media.bus.iam.port.dto.stop.ManagedStop
import com.media.bus.iam.port.dto.stop.RouteFileImportResponse
import com.media.bus.iam.port.dto.stop.RouteFileStopRow
import org.springframework.stereotype.Service
import java.util.*

/** 등급표와 관리 대상 정류장 Facade. 감사 로그에는 건수만 남기고 정류장 이름과 등급은 남기지 않는다 */
@Service
class AdminStopGradeFacade(
    private val stopGradeAdminPort: StopGradeAdminPort,
    private val auditLogService: AuditLogService,
) {

    fun importRouteFileStops(adminId: UUID, rows: List<RouteFileStopRow>): RouteFileImportResponse {
        val result = stopGradeAdminPort.importRouteFileStops(rows, adminId)
        auditLogService.adminAction(
            adminId,
            AuditAction.STOP_ROUTE_FILE_IMPORT,
            AuditTargetType.STOP,
            null,
            "insertedCount" to result.insertedCount,
            "existingCount" to result.existingCount,
            "rejectedCount" to result.rejectedCount,
        )

        return result
    }

    fun getGradeTables(): List<GradeTable> = stopGradeAdminPort.getGradeTables()

    fun createGradeTable(adminId: UUID, request: CreateGradeTableRequest): GradeTable {
        val created = stopGradeAdminPort.createGradeTable(request.baseDate, request.declaredCount, request.memo, adminId)
        auditLogService.adminAction(
            adminId,
            AuditAction.STOP_GRADE_TABLE_CREATE,
            AuditTargetType.STOP_GRADE_TABLE,
            created.id,
            "declaredCount" to created.declaredCount,
        )

        return created
    }

    fun appendGradeRows(
        adminId: UUID,
        tableId: UUID,
        rows: List<GradeTableRow>,
    ): GradeTableRowsResponse {
        val result = stopGradeAdminPort.appendGradeRows(tableId, rows)
        auditLogService.adminAction(
            adminId,
            AuditAction.STOP_GRADE_ROWS_APPEND,
            AuditTargetType.STOP_GRADE_TABLE,
            tableId,
            "receivedCount" to result.receivedCount,
            "rowCount" to result.rowCount,
        )

        return result
    }

    fun getGradeReport(tableId: UUID): GradeReport = stopGradeAdminPort.getGradeReport(tableId)

    fun activateGradeTable(adminId: UUID, tableId: UUID): GradeActivateResponse {
        val result = stopGradeAdminPort.activateGradeTable(tableId, adminId)
        auditLogService.adminAction(
            adminId,
            AuditAction.STOP_GRADE_TABLE_ACTIVATE,
            AuditTargetType.STOP_GRADE_TABLE,
            tableId,
            "registeredCount" to result.registeredCount,
            "unregisteredCount" to result.unregisteredCount,
        )

        return result
    }

    fun deleteGradeTable(adminId: UUID, tableId: UUID) {
        val deleted = stopGradeAdminPort.deleteGradeTable(tableId)
        auditLogService.adminAction(
            adminId,
            AuditAction.STOP_GRADE_TABLE_DELETE,
            AuditTargetType.STOP_GRADE_TABLE,
            deleted.id,
            "rowCount" to deleted.rowCount,
        )
    }

    fun getManagedStops(
        keyword: String?,
        grade: String?,
        page: Int,
        size: Int,
    ): PageResult<ManagedStop> = stopGradeAdminPort.getManagedStops(keyword, grade, page, size)
}
