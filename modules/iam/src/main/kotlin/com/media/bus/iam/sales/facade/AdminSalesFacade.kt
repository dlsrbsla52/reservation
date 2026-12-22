package com.media.bus.iam.sales.facade

import com.media.bus.common.web.wrapper.PageResult
import com.media.bus.iam.audit.AuditAction
import com.media.bus.iam.audit.AuditTargetType
import com.media.bus.iam.audit.service.AuditLogService
import com.media.bus.iam.auth.session.LoginSessionService
import com.media.bus.iam.partner.service.PartnerAccountService
import com.media.bus.iam.sales.dto.*
import com.media.bus.iam.sales.entity.enums.SalesAgencyStatus
import com.media.bus.iam.sales.service.SalesAgencyService
import com.media.bus.iam.sales.service.SalesCalendar
import com.media.bus.iam.sales.service.SellerTypeService
import org.slf4j.LoggerFactory
import org.springframework.dao.DataAccessException
import org.springframework.stereotype.Service
import java.time.LocalDate
import java.util.*

/** 대행사·판매자 유형 관리 Facade. 감사 로그는 서비스의 트랜잭션이 끝나 DB 연결을 돌려준 뒤에 기록한다 */
@Service
class AdminSalesFacade(
    private val salesAgencyService: SalesAgencyService,
    private val sellerTypeService: SellerTypeService,
    private val auditLogService: AuditLogService,
    private val salesCalendar: SalesCalendar,
    private val partnerAccountService: PartnerAccountService,
    private val loginSessionService: LoginSessionService,
) {

    private val log = LoggerFactory.getLogger(javaClass)

    fun findAgencies(status: SalesAgencyStatus?): List<SalesAgencyResponse> = salesAgencyService.findAll(status)

    fun findAgency(agencyId: UUID): SalesAgencyResponse = salesAgencyService.find(agencyId)

    fun createAgency(adminId: UUID, request: CreateSalesAgencyRequest): SalesAgencyResponse =
        salesAgencyService.create(request.name, adminId).also {
            auditLogService.adminAction(
                adminId,
                AuditAction.SALES_AGENCY_CREATE,
                AuditTargetType.SALES_AGENCY,
                it.id,
                *agencyValues(it).toList().toTypedArray(),
            )
        }

    /** 대행사를 바꾸고 감사 기록을 남긴다. 거래를 멈추면 그 뒤에 파트너의 세션을 모두 끝낸다 */
    fun updateAgency(
        adminId: UUID,
        agencyId: UUID,
        request: UpdateSalesAgencyRequest,
    ): SalesAgencyResponse {
        val change = salesAgencyService.update(agencyId, request.name, request.status, adminId)
        auditLogService.adminChange(
            adminId,
            AuditAction.SALES_AGENCY_CHANGE,
            AuditTargetType.SALES_AGENCY,
            agencyId,
            agencyValues(change.before),
            agencyValues(change.after),
        )

        if (change.after.status == SalesAgencyStatus.INACTIVE && change.before?.status != SalesAgencyStatus.INACTIVE) {
            partnerAccountService.findMemberIds(agencyId).forEach(::endSessions)
        }

        return change.after
    }

    /** 판매자 목록을 기준일(없으면 오늘) 유형과 함께 돌려주고, 회원 검색과 같이 조건 이름과 건수만 감사 기록한다 */
    fun findSellers(
        adminId: UUID,
        date: LocalDate?,
        sellerType: SellerTypeFilter?,
        keyword: String?,
        page: Int,
        size: Int,
    ): PageResult<SellerListResponse> {
        val condition = SellerSearchCondition(date ?: salesCalendar.today(), sellerType, keyword, page, size)

        return sellerTypeService.findSellers(condition).also {
            val conditions = listOfNotNull(
                "date".takeIf { date != null },
                "sellerType".takeIf { sellerType != null },
                "keyword".takeUnless { keyword.isNullOrBlank() },
            )
            auditLogService.adminAction(
                adminId,
                AuditAction.MEMBER_SEARCH,
                AuditTargetType.MEMBER,
                null,
                "conditions" to conditions,
                "count" to it.items.size,
            )
        }
    }

    fun findSellerTypes(memberId: UUID): List<SellerTypePeriodResponse> = sellerTypeService.findPeriods(memberId)

    /** 기간을 넣고 새 기간 값과 자동으로 끝낸 이전 기간의 id·종료일을 감사 기록한다 */
    fun addSellerType(
        adminId: UUID,
        memberId: UUID,
        request: CreateSellerTypePeriodRequest,
    ): SellerTypePeriodResponse {
        val change = sellerTypeService.addPeriod(memberId, request, adminId)
        val closed = change.linked?.after
        auditLogService.adminAction(
            adminId,
            AuditAction.SELLER_TYPE_ADD,
            AuditTargetType.SELLER_TYPE_PERIOD,
            change.period.id,
            *periodValues(change.period),
            "closedPeriodId" to closed?.id?.toString(),
            "closedPeriodTo" to closed?.effectiveTo?.toString(),
        )

        return change.period
    }

    /** 기간을 취소하고 취소한 기간 값과 다시 연 이전 기간의 id·다시 비운 종료일을 감사 기록한다 */
    fun cancelSellerType(
        adminId: UUID,
        memberId: UUID,
        periodId: UUID,
    ): SellerTypePeriodCancelResponse {
        val change = sellerTypeService.cancelPeriod(memberId, periodId)
        val reopened = change.linked
        auditLogService.adminAction(
            adminId,
            AuditAction.SELLER_TYPE_CANCEL,
            AuditTargetType.SELLER_TYPE_PERIOD,
            change.period.id,
            *periodValues(change.period),
            "reopenedPeriodId" to reopened?.after?.id?.toString(),
            "reopenedPeriodTo" to reopened?.before?.effectiveTo?.toString(),
        )

        return SellerTypePeriodCancelResponse(cancelled = change.period, reopened = reopened?.after)
    }

    /** 세션 저장소 장애로 끝내지 못하면 ERROR만 남긴다. 남은 세션은 로그인 재확인에서 끊긴다 */
    private fun endSessions(memberId: UUID) {
        try {
            loginSessionService.endAll(memberId)
        } catch (e: DataAccessException) {
            log.error("[AdminSalesFacade] 거래 중지 뒤 파트너 세션 끝내기 실패. memberId={}", memberId, e)
        }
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
