package com.media.bus.iam.sales.facade

import com.media.bus.iam.audit.AuditAction
import com.media.bus.iam.audit.AuditTargetType
import com.media.bus.iam.audit.service.AuditLogService
import com.media.bus.iam.sales.dto.*
import com.media.bus.iam.sales.entity.enums.SellerType
import com.media.bus.iam.sales.service.CommissionRateService
import com.media.bus.iam.sales.service.SalesAgencyRateService
import com.media.bus.iam.sales.service.SalesCalendar
import org.springframework.stereotype.Service
import java.time.LocalDate
import java.util.*

/** 수수료 요율표·할증 자치구·대행사 요율 판 관리 Facade. 서비스의 트랜잭션이 끝나 DB 연결을 돌려준 뒤 새 판 값과 대신한 이전 판 id를 감사 기록한다 */
@Service
class AdminCommissionPolicyFacade(
    private val commissionRateService: CommissionRateService,
    private val salesAgencyRateService: SalesAgencyRateService,
    private val auditLogService: AuditLogService,
    private val salesCalendar: SalesCalendar,
) {

    fun findRateTables(sellerType: SellerType?): List<CommissionRateTableResponse> = commissionRateService.findRateTables(sellerType)

    /** 기준일(없으면 오늘)에 적용되는 요율표와 할증 자치구 목록을 돌려준다 */
    fun findEffective(date: LocalDate?): EffectiveCommissionPolicyResponse =
        commissionRateService.findEffective(date ?: salesCalendar.today())

    fun createRateTable(adminId: UUID, request: CreateCommissionRateTableRequest): CommissionRateTableResponse =
        commissionRateService.createRateTable(request, adminId).also { auditRateTable(adminId, it) }.after

    /** 판을 한 트랜잭션으로 모두 쌓은 뒤 만들어진 판마다 단건 등록과 같은 형식으로 감사 기록한다 */
    fun createPolicyVersions(adminId: UUID, request: CreateCommissionPolicyVersionsRequest): CommissionPolicyVersionsResponse {
        val change = commissionRateService.createPolicyVersions(request, adminId)
        change.incentive?.let { auditRateTable(adminId, it) }
        change.salaried?.let { auditRateTable(adminId, it) }
        change.premiumDistricts?.let { auditPremiumDistrict(adminId, it) }

        return CommissionPolicyVersionsResponse(
            effectiveFrom = change.effectiveFrom,
            incentive = change.incentive?.after,
            salaried = change.salaried?.after,
            premiumDistricts = change.premiumDistricts?.after,
        )
    }

    fun findPremiumDistrictVersions(): List<PremiumDistrictVersionResponse> = commissionRateService.findPremiumDistrictVersions()

    fun createPremiumDistrictVersion(adminId: UUID, request: CreatePremiumDistrictVersionRequest): PremiumDistrictVersionResponse =
        commissionRateService.createPremiumDistrictVersion(request, adminId).also { auditPremiumDistrict(adminId, it) }.after

    fun findAgencyRates(agencyId: UUID): List<SalesAgencyRateResponse> = salesAgencyRateService.findAgencyRates(agencyId)

    fun createAgencyRate(
        adminId: UUID,
        agencyId: UUID,
        request: CreateSalesAgencyRateRequest,
    ): SalesAgencyRateResponse {
        val change = salesAgencyRateService.createAgencyRate(agencyId, request, adminId)
        val created = change.after
        auditLogService.adminAction(
            adminId,
            AuditAction.SALES_AGENCY_RATE_CREATE,
            AuditTargetType.SALES_AGENCY_RATE,
            created.id,
            *agencyRateValues(created),
            SUPERSEDED_ID to change.before?.id?.toString(),
        )

        return created
    }

    private fun auditRateTable(adminId: UUID, change: Change<CommissionRateTableResponse>) = auditLogService.adminAction(
        adminId,
        AuditAction.COMMISSION_RATE_TABLE_CREATE,
        AuditTargetType.COMMISSION_RATE_TABLE,
        change.after.id,
        *rateTableValues(change.after),
        SUPERSEDED_ID to change.before?.id?.toString(),
    )

    private fun auditPremiumDistrict(adminId: UUID, change: Change<PremiumDistrictVersionResponse>) = auditLogService.adminAction(
        adminId,
        AuditAction.COMMISSION_PREMIUM_DISTRICT_CREATE,
        AuditTargetType.COMMISSION_PREMIUM_DISTRICT,
        change.after.id,
        *premiumDistrictValues(change.after),
        SUPERSEDED_ID to change.before?.id?.toString(),
    )

    private fun rateTableValues(table: CommissionRateTableResponse): Array<Pair<String, Any?>> = arrayOf(
        "id" to table.id.toString(),
        "sellerType" to table.sellerType.name,
        "effectiveFrom" to table.effectiveFrom.toString(),
        "revision" to table.revision,
        "baseRate" to table.baseRate.toPlainString(),
        "premiumRate" to table.premiumRate.toPlainString(),
        "lowTierCount" to table.lowTierCount,
        "lowTierRate" to table.lowTierRate?.toPlainString(),
        "premiumCountsTowardTier" to table.premiumCountsTowardTier,
    )

    private fun premiumDistrictValues(version: PremiumDistrictVersionResponse): Array<Pair<String, Any?>> = arrayOf(
        "id" to version.id.toString(),
        "effectiveFrom" to version.effectiveFrom.toString(),
        "revision" to version.revision,
        "districts" to version.districts.map { mapOf("sidoCode" to it.sidoCode, "sigunguCode" to it.sigunguCode) },
    )

    private fun agencyRateValues(rate: SalesAgencyRateResponse): Array<Pair<String, Any?>> = arrayOf(
        "id" to rate.id.toString(),
        "agencyId" to rate.agencyId.toString(),
        "rate" to rate.rate.toPlainString(),
        "effectiveFrom" to rate.effectiveFrom.toString(),
        "revision" to rate.revision,
    )

    private companion object {

        const val SUPERSEDED_ID = "supersededId"
    }
}
