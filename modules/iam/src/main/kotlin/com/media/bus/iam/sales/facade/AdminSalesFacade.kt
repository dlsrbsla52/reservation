package com.media.bus.iam.sales.facade

import com.media.bus.iam.audit.AuditAction
import com.media.bus.iam.audit.AuditTargetType
import com.media.bus.iam.audit.service.AuditLogService
import com.media.bus.iam.sales.dto.*
import com.media.bus.iam.sales.entity.enums.SalesAgencyStatus
import com.media.bus.iam.sales.service.SalesAgencyService
import com.media.bus.iam.sales.service.SellerTypeService
import org.springframework.stereotype.Service
import java.util.*

/** 대행사·판매자 유형 관리 Facade. 감사 로그는 서비스의 트랜잭션이 끝나 DB 연결을 돌려준 뒤에 기록한다 */
@Service
class AdminSalesFacade(
    private val salesAgencyService: SalesAgencyService,
    private val sellerTypeService: SellerTypeService,
    private val auditLogService: AuditLogService,
) {

    fun findAgencies(status: SalesAgencyStatus?): List<SalesAgencyResponse> = salesAgencyService.findAll(status)

    fun findAgency(agencyId: UUID): SalesAgencyResponse = salesAgencyService.find(agencyId)

    fun createAgency(adminId: UUID, request: CreateSalesAgencyRequest): SalesAgencyResponse =
        salesAgencyService.create(request.name, adminId).also {
            auditLogService.adminAction(
                adminId, AuditAction.SALES_AGENCY_CREATE, AuditTargetType.SALES_AGENCY, it.id,
                "name" to it.name, "status" to it.status.name,
            )
        }

    fun updateAgency(adminId: UUID, agencyId: UUID, request: UpdateSalesAgencyRequest): SalesAgencyResponse {
        val change = salesAgencyService.update(agencyId, request.name, request.status, adminId)
        auditLogService.adminChange(
            adminId, AuditAction.SALES_AGENCY_CHANGE, AuditTargetType.SALES_AGENCY, agencyId,
            agencyValues(change.before), agencyValues(change.after),
        )
        return change.after
    }

    fun findSellerTypes(memberId: UUID): List<SellerTypePeriodResponse> = sellerTypeService.findPeriods(memberId)

    fun addSellerType(adminId: UUID, memberId: UUID, request: CreateSellerTypePeriodRequest): SellerTypePeriodResponse {
        val change = sellerTypeService.addPeriod(memberId, request, adminId)
        val previous = change.previous
        auditLogService.adminChange(
            adminId, AuditAction.SELLER_TYPE_CHANGE, AuditTargetType.MEMBER, memberId,
            before = mapOf(
                "sellerType" to previous?.sellerType?.name,
                "effectiveFrom" to previous?.effectiveFrom?.toString(),
                "effectiveTo" to previous?.effectiveTo?.toString(),
            ),
            after = mapOf(
                "sellerType" to change.created.sellerType.name,
                "effectiveFrom" to change.created.effectiveFrom.toString(),
                "effectiveTo" to change.created.effectiveTo?.toString(),
                "periodId" to change.created.id.toString(),
                "closedPreviousTo" to change.closedPreviousTo?.toString(),
            ),
        )
        return change.created
    }

    fun cancelSellerType(adminId: UUID, memberId: UUID, periodId: UUID): SellerTypePeriodCancelResponse {
        val cancellation = sellerTypeService.cancelPeriod(memberId, periodId)
        val cancelled = cancellation.cancelled
        auditLogService.adminChange(
            adminId, AuditAction.SELLER_TYPE_CHANGE, AuditTargetType.MEMBER, memberId,
            before = mapOf(
                "periodId" to cancelled.id.toString(),
                "sellerType" to cancelled.sellerType.name,
                "effectiveFrom" to cancelled.effectiveFrom.toString(),
                "effectiveTo" to cancelled.effectiveTo?.toString(),
                "reopenedPeriodId" to cancellation.reopenedBefore?.id?.toString(),
                "reopenedEffectiveTo" to cancellation.reopenedBefore?.effectiveTo?.toString(),
            ),
            after = mapOf(
                "periodId" to null,
                "sellerType" to null,
                "effectiveFrom" to null,
                "effectiveTo" to null,
                "reopenedPeriodId" to cancellation.reopened?.id?.toString(),
                "reopenedEffectiveTo" to cancellation.reopened?.effectiveTo?.toString(),
            ),
        )
        return SellerTypePeriodCancelResponse(cancelled = cancelled, reopened = cancellation.reopened)
    }

    private fun agencyValues(agency: SalesAgencyResponse): Map<String, String?> =
        mapOf("name" to agency.name, "status" to agency.status.name)
}
