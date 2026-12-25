package com.media.bus.iam.sales.zone.facade

import com.media.bus.iam.audit.AuditAction
import com.media.bus.iam.audit.AuditTargetType
import com.media.bus.iam.audit.service.AuditLogService
import com.media.bus.iam.sales.service.SalesCalendar
import com.media.bus.iam.sales.zone.dto.AddSalesZoneDistrictsRequest
import com.media.bus.iam.sales.zone.dto.CreateSalesZoneRequest
import com.media.bus.iam.sales.zone.dto.SalesZone
import com.media.bus.iam.sales.zone.service.SalesZoneService
import org.springframework.stereotype.Service
import java.time.LocalDate
import java.util.*

/** 판매 구역 관리 Facade. 감사 로그는 서비스의 트랜잭션이 끝난 뒤에 기록한다 */
@Service
class AdminSalesZoneFacade(
    private val salesZoneService: SalesZoneService,
    private val auditLogService: AuditLogService,
    private val salesCalendar: SalesCalendar,
) {

    /** date가 없으면 오늘(한국 날짜)이다 */
    fun findZones(date: LocalDate?): List<SalesZone> = salesZoneService.findAll(date ?: salesCalendar.today())

    fun create(adminId: UUID, request: CreateSalesZoneRequest): SalesZone {
        val zone = salesZoneService.create(request.name, request.zoneType, request.agencyId, adminId)
        auditLogService.adminAction(
            adminId,
            AuditAction.SALES_ZONE_CREATE,
            AuditTargetType.SALES_ZONE,
            zone.id,
            "name" to zone.name,
            "zoneType" to zone.zoneType.name,
            "agencyId" to zone.agencyId?.toString(),
        )

        return zone
    }

    fun rename(
        adminId: UUID,
        zoneId: UUID,
        name: String,
    ): SalesZone {
        val change = salesZoneService.rename(zoneId, name, adminId)
        auditLogService.adminChange(
            adminId,
            AuditAction.SALES_ZONE_CHANGE,
            AuditTargetType.SALES_ZONE,
            zoneId,
            mapOf("name" to change.before?.name),
            mapOf("name" to change.after.name),
        )

        return change.after
    }

    fun addDistricts(
        adminId: UUID,
        zoneId: UUID,
        request: AddSalesZoneDistrictsRequest,
    ): SalesZone {
        val change = salesZoneService.addDistricts(zoneId, request.regionCodes, request.effectiveFrom, adminId)
        auditLogService.adminAction(
            adminId,
            AuditAction.SALES_ZONE_DISTRICT_ADD,
            AuditTargetType.SALES_ZONE,
            zoneId,
            "regionCodes" to request.regionCodes,
            "effectiveFrom" to request.effectiveFrom.toString(),
        )

        return change.after
    }

    fun endDistrict(
        adminId: UUID,
        zoneId: UUID,
        districtId: UUID,
        effectiveTo: LocalDate,
    ): SalesZone {
        val ended = salesZoneService.endDistrict(zoneId, districtId, effectiveTo, adminId)
        auditLogService.adminAction(
            adminId,
            AuditAction.SALES_ZONE_DISTRICT_END,
            AuditTargetType.SALES_ZONE,
            zoneId,
            "districtId" to districtId.toString(),
            "regionCode" to ended.regionCode,
            "previousEffectiveFrom" to ended.previousEffectiveFrom.toString(),
            "previousEffectiveTo" to ended.previousEffectiveTo?.toString(),
            "effectiveTo" to effectiveTo.toString(),
            "removed" to ended.removed,
        )

        return ended.after
    }
}
