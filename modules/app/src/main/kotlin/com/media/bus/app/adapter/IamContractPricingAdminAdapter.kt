package com.media.bus.app.adapter

import com.media.bus.iam.port.ContractPricingAdminPort
import com.media.bus.iam.port.dto.reservation.PricingDiscountTier
import com.media.bus.iam.port.dto.reservation.PricingPlanTerms
import com.media.bus.iam.port.dto.reservation.PricingPolicyInfo
import com.media.bus.reservation.contract.dto.response.ContractPricingPolicyView
import com.media.bus.reservation.contract.pricing.DiscountTier
import com.media.bus.reservation.contract.pricing.PaymentPlan
import com.media.bus.reservation.contract.service.ContractPricingPolicyFacade
import org.springframework.stereotype.Component
import java.util.*
import com.media.bus.iam.port.dto.reservation.CreatePricingPolicyRequest as IamCreatePricingPolicyRequest
import com.media.bus.reservation.contract.dto.request.CreatePricingPolicyRequest as ReservationCreatePricingPolicyRequest

/** iam 계약 판매 조건 관리 → reservation 어댑터 */
@Component
class IamContractPricingAdminAdapter(
    private val contractPricingPolicyFacade: ContractPricingPolicyFacade,
) : ContractPricingAdminPort {

    override fun getPricingPolicies(): List<PricingPolicyInfo> =
        callProvider { contractPricingPolicyFacade.getPolicies().map(::toPricingPolicyInfo) }

    override fun createPricingPolicy(request: IamCreatePricingPolicyRequest, adminId: UUID): PricingPolicyInfo = callProvider {
        val created = contractPricingPolicyFacade.createPolicy(
            ReservationCreatePricingPolicyRequest(
                effectiveFrom = request.effectiveFrom,
                shortTermSurchargeMonthly = request.shortTermSurchargeMonthly,
                shortTermMaxMonths = request.shortTermMaxMonths,
                benefitMinMonths = request.benefitMinMonths,
                benefitMaxMonths = request.benefitMaxMonths,
                freeDesignChangesPerYear = request.freeDesignChangesPerYear,
                terminationNoticeDays = request.terminationNoticeDays,
                billingMonthsAfterTermination = request.billingMonthsAfterTermination,
                plans = request.plans.map { plan ->
                    ReservationCreatePricingPolicyRequest.Plan(
                        paymentPlan = parseCode(plan.paymentPlan, PaymentPlan::fromName),
                        bonusMonths = plan.bonusMonths,
                        discountTiers = plan.discountTiers.map { DiscountTier(it.minPaidStops, it.discountRate) },
                    )
                },
            ),
            adminId,
        )
        toPricingPolicyInfo(created)
    }

    override fun deletePricingPolicy(policyId: UUID): PricingPolicyInfo =
        callProvider { toPricingPolicyInfo(contractPricingPolicyFacade.deletePolicy(policyId)) }

    private fun toPricingPolicyInfo(view: ContractPricingPolicyView): PricingPolicyInfo {
        val rule = view.rule

        return PricingPolicyInfo(
            id = view.id,
            effectiveFrom = view.effectiveFrom,
            state = view.state.name,
            shortTermSurchargeMonthly = rule.shortTermSurchargeMonthly,
            shortTermMaxMonths = rule.shortTermMaxMonths,
            benefitMinMonths = rule.benefitMinMonths,
            benefitMaxMonths = rule.benefitMaxMonths,
            freeDesignChangesPerYear = rule.freeDesignChangesPerYear,
            terminationNoticeDays = rule.terminationNoticeDays,
            billingMonthsAfterTermination = rule.billingMonthsAfterTermination,
            plans = PaymentPlan.entries.mapNotNull { plan ->
                rule.planTerms[plan]?.let { terms ->
                    PricingPlanTerms(
                        paymentPlan = plan.name,
                        bonusMonths = terms.bonusMonths,
                        discountTiers = terms.discountTiers.map { PricingDiscountTier(it.minPaidStops, it.rate) },
                    )
                }
            },
            createdBy = view.createdBy,
            createdAt = view.createdAt,
        )
    }
}
