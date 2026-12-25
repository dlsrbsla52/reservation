package com.media.bus.iam.admin.facade

import com.media.bus.contract.security.MemberPrincipal
import com.media.bus.iam.admin.dto.ContractPricingPolicyResponse
import com.media.bus.iam.admin.dto.CreateContractPricingPolicyRequest
import com.media.bus.iam.audit.AuditAction
import com.media.bus.iam.audit.AuditTargetType
import com.media.bus.iam.audit.service.AuditLogService
import com.media.bus.iam.port.ContractPricingAdminPort
import com.media.bus.iam.port.dto.reservation.PricingPolicyInfo
import org.springframework.stereotype.Service
import java.util.*

/** 계약 판매 조건 판 관리 Facade. 감사 기록은 reservation 저장이 끝난 뒤 트랜잭션 밖에서 남긴다 */
@Service
class AdminContractPricingFacade(
    private val contractPricingAdminPort: ContractPricingAdminPort,
    private val auditLogService: AuditLogService,
) {

    fun getPolicies(): List<ContractPricingPolicyResponse> =
        contractPricingAdminPort.getPricingPolicies().map(ContractPricingPolicyResponse::from)

    /** 판을 등록하고 등록한 값 전체를 감사 기록에 남긴다. */
    fun createPolicy(principal: MemberPrincipal, request: CreateContractPricingPolicyRequest): ContractPricingPolicyResponse {
        val created = contractPricingAdminPort.createPricingPolicy(request.toPortRequest(), principal.id)
        auditLogService.adminAction(
            principal.id,
            AuditAction.CONTRACT_PRICING_POLICY_CREATE,
            AuditTargetType.CONTRACT_PRICING_POLICY,
            created.id,
            *auditValues(created),
        )

        return ContractPricingPolicyResponse.from(created)
    }

    /** 적용 전 판을 지우고 지운 값 전체를 감사 기록에 남긴다. */
    fun deletePolicy(principal: MemberPrincipal, policyId: UUID) {
        val deleted = contractPricingAdminPort.deletePricingPolicy(policyId)
        auditLogService.adminAction(
            principal.id,
            AuditAction.CONTRACT_PRICING_POLICY_DELETE,
            AuditTargetType.CONTRACT_PRICING_POLICY,
            deleted.id,
            *auditValues(deleted),
        )
    }

    private fun auditValues(info: PricingPolicyInfo): Array<Pair<String, Any?>> = arrayOf(
        "effectiveFrom" to info.effectiveFrom.toString(),
        "shortTermSurchargeMonthly" to info.shortTermSurchargeMonthly.toPlainString(),
        "shortTermMaxMonths" to info.shortTermMaxMonths,
        "benefitMinMonths" to info.benefitMinMonths,
        "benefitMaxMonths" to info.benefitMaxMonths,
        "freeDesignChangesPerYear" to info.freeDesignChangesPerYear,
        "terminationNoticeDays" to info.terminationNoticeDays,
        "billingMonthsAfterTermination" to info.billingMonthsAfterTermination,
        "plans" to info.plans.map { plan ->
            mapOf(
                "paymentPlan" to plan.paymentPlan,
                "bonusMonths" to plan.bonusMonths,
                "discountTiers" to plan.discountTiers.map {
                    mapOf("minPaidStops" to it.minPaidStops, "discountRate" to it.discountRate.toPlainString())
                },
            )
        },
    )
}
