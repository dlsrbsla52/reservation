package com.media.bus.iam.sales.facade

import com.media.bus.iam.audit.AuditAction
import com.media.bus.iam.audit.AuditTargetType
import com.media.bus.iam.audit.service.AuditLogService
import com.media.bus.iam.sales.dto.*
import com.media.bus.iam.sales.entity.enums.SellerType
import com.media.bus.iam.sales.service.CommissionRateService
import com.media.bus.iam.sales.service.SalesCalendar
import org.springframework.stereotype.Service
import java.time.LocalDate
import java.util.*

/** 수수료 요율표·할증 자치구·대행사 요율 관리 Facade. 감사 로그는 서비스의 트랜잭션이 끝나 DB 연결을 돌려준 뒤에 전후 값과 함께 기록한다 */
@Service
class AdminCommissionPolicyFacade(
    private val commissionRateService: CommissionRateService,
    private val auditLogService: AuditLogService,
    private val salesCalendar: SalesCalendar,
) {

    fun findRateTables(sellerType: SellerType?): List<CommissionRateTableResponse> = commissionRateService.findRateTables(sellerType)

    /** 기준일(없으면 오늘)에 적용되는 요율표와 할증 자치구 목록을 돌려준다 */
    fun findEffective(date: LocalDate?): EffectiveCommissionPolicyResponse =
        commissionRateService.findEffective(date ?: salesCalendar.today())

    fun createRateTable(adminId: UUID, request: CreateCommissionRateTableRequest): CommissionRateTableResponse {
        val change = commissionRateService.createRateTable(request, adminId)
        auditLogService.adminChange(
            adminId, AuditAction.COMMISSION_RATE_TABLE_CHANGE, AuditTargetType.COMMISSION_RATE_TABLE, change.after.id,
            rateTableValues(change.before), rateTableValues(change.after),
        )
        return change.after
    }

    fun findPremiumDistrictVersions(): List<PremiumDistrictVersionResponse> = commissionRateService.findPremiumDistrictVersions()

    fun createPremiumDistrictVersion(adminId: UUID, request: CreatePremiumDistrictVersionRequest): PremiumDistrictVersionResponse {
        val change = commissionRateService.createPremiumDistrictVersion(request, adminId)
        auditLogService.adminChange(
            adminId, AuditAction.COMMISSION_PREMIUM_DISTRICT_CHANGE, AuditTargetType.COMMISSION_PREMIUM_DISTRICT, change.after.id,
            premiumDistrictValues(change.before), premiumDistrictValues(change.after),
        )
        return change.after
    }

    fun findAgencyRates(agencyId: UUID): List<SalesAgencyRateResponse> = commissionRateService.findAgencyRates(agencyId)

    fun createAgencyRate(adminId: UUID, agencyId: UUID, request: CreateSalesAgencyRateRequest): SalesAgencyRateResponse {
        val change = commissionRateService.createAgencyRate(agencyId, request, adminId)
        auditLogService.adminChange(
            adminId, AuditAction.SALES_AGENCY_RATE_CHANGE, AuditTargetType.SALES_AGENCY, agencyId,
            before = mapOf(
                "rate" to change.before?.rate?.toPlainString(),
                "effectiveFrom" to change.before?.effectiveFrom?.toString(),
                "revision" to change.before?.revision?.toString(),
                "rateId" to change.before?.id?.toString(),
            ),
            after = mapOf(
                "rate" to change.after.rate.toPlainString(),
                "effectiveFrom" to change.after.effectiveFrom.toString(),
                "revision" to change.after.revision.toString(),
                "rateId" to change.after.id.toString(),
            ),
        )
        return change.after
    }

    private fun rateTableValues(table: CommissionRateTableResponse?): Map<String, String?> = mapOf(
        "rateTableId" to table?.id?.toString(),
        "sellerType" to table?.sellerType?.name,
        "effectiveFrom" to table?.effectiveFrom?.toString(),
        "revision" to table?.revision?.toString(),
        "baseRate" to table?.baseRate?.toPlainString(),
        "premiumRate" to table?.premiumRate?.toPlainString(),
        "lowTierCount" to table?.lowTierCount?.toString(),
        "lowTierRate" to table?.lowTierRate?.toPlainString(),
        "premiumCountsTowardTier" to table?.premiumCountsTowardTier?.toString(),
    )

    private fun premiumDistrictValues(version: PremiumDistrictVersionResponse?): Map<String, String?> = mapOf(
        "versionId" to version?.id?.toString(),
        "effectiveFrom" to version?.effectiveFrom?.toString(),
        "revision" to version?.revision?.toString(),
        "districts" to version?.districts?.joinToString(",") { "${it.sidoCode}/${it.sigunguCode}" },
    )
}
