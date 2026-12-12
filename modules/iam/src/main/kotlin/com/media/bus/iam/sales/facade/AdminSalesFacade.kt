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
                *agencyValues(it).toList().toTypedArray(),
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

    /** 기간을 넣고 새 기간 값과 자동으로 끝낸 이전 기간의 id·종료일을 감사 기록한다 */
    fun addSellerType(adminId: UUID, memberId: UUID, request: CreateSellerTypePeriodRequest): SellerTypePeriodResponse {
        val change = sellerTypeService.addPeriod(memberId, request, adminId)
        val closed = change.linked?.after
        auditLogService.adminAction(
            adminId, AuditAction.SELLER_TYPE_ADD, AuditTargetType.SELLER_TYPE_PERIOD, change.period.id,
            *periodValues(change.period),
            "closedPeriodId" to closed?.id?.toString(),
            "closedPeriodTo" to closed?.effectiveTo?.toString(),
        )
        return change.period
    }

    /** 기간을 취소하고 취소한 기간 값과 다시 연 이전 기간의 id·다시 비운 종료일을 감사 기록한다 */
    fun cancelSellerType(adminId: UUID, memberId: UUID, periodId: UUID): SellerTypePeriodCancelResponse {
        val change = sellerTypeService.cancelPeriod(memberId, periodId)
        val reopened = change.linked
        auditLogService.adminAction(
            adminId, AuditAction.SELLER_TYPE_CANCEL, AuditTargetType.SELLER_TYPE_PERIOD, change.period.id,
            *periodValues(change.period),
            "reopenedPeriodId" to reopened?.after?.id?.toString(),
            "reopenedPeriodTo" to reopened?.before?.effectiveTo?.toString(),
        )
        return SellerTypePeriodCancelResponse(cancelled = change.period, reopened = reopened?.after)
    }

    private fun agencyValues(agency: SalesAgencyResponse?): Map<String, String?> =
        mapOf("name" to agency?.name, "status" to agency?.status?.name)

    private fun periodValues(period: SellerTypePeriodResponse): Array<Pair<String, Any?>> = arrayOf(
        "id" to period.id.toString(),
        "memberId" to period.memberId.toString(),
        "sellerType" to period.sellerType.name,
        "effectiveFrom" to period.effectiveFrom.toString(),
        "effectiveTo" to period.effectiveTo?.toString(),
    )
}
