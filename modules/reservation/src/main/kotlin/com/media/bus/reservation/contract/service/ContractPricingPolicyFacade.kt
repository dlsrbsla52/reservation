package com.media.bus.reservation.contract.service

import com.media.bus.common.exceptions.BusinessException
import com.media.bus.reservation.contract.dto.request.CreatePricingPolicyRequest
import com.media.bus.reservation.contract.dto.response.ContractPricingPolicyView
import com.media.bus.reservation.contract.pricing.PlanTerms
import com.media.bus.reservation.contract.pricing.PricingRule
import com.media.bus.reservation.contract.result.ContractResult
import org.springframework.stereotype.Service
import java.time.Clock
import java.time.LocalDate
import java.time.ZoneId
import java.util.*

/** 관리자 판매 조건 진입점. 입력을 `PricingRule`로 검증하고 오늘 날짜(KST)를 정해 서비스에 넘긴다 */
@Service
class ContractPricingPolicyFacade(
    private val contractPricingPolicyService: ContractPricingPolicyService,
    private val clock: Clock = Clock.systemUTC(),
) {

    /** 모든 판을 적용 시작일이 늦은 순으로 오늘 기준 상태와 함께 조회한다. */
    fun getPolicies(): List<ContractPricingPolicyView> = contractPricingPolicyService.findAll(today())

    /** 새 판을 등록한다. 적용 시작일은 내일(KST) 이후여야 한다. */
    fun createPolicy(request: CreatePricingPolicyRequest, adminId: UUID): ContractPricingPolicyView {
        val rule = toRule(request)

        return contractPricingPolicyService.create(request.effectiveFrom, rule, adminId, today())
    }

    /** 아직 적용이 시작되지 않은 판을 지운다. 오늘은 서비스가 판을 잠근 뒤에 정한다. */
    fun deletePolicy(policyId: UUID): ContractPricingPolicyView = contractPricingPolicyService.delete(policyId, ::today)

    private fun toRule(request: CreatePricingPolicyRequest): PricingRule {
        val plans = request.plans

        if (plans.map { it.paymentPlan }.toSet().size != plans.size) {
            throw BusinessException(ContractResult.PRICING_POLICY_INVALID_PLAN_TERMS)
        }

        return PricingRule(
            planTerms = plans.associate { it.paymentPlan to PlanTerms(it.bonusMonths, it.discountTiers) },
            shortTermSurchargeMonthly = request.shortTermSurchargeMonthly,
            shortTermMaxMonths = request.shortTermMaxMonths,
            benefitMinMonths = request.benefitMinMonths,
            benefitMaxMonths = request.benefitMaxMonths,
            freeDesignChangesPerYear = request.freeDesignChangesPerYear,
            terminationNoticeDays = request.terminationNoticeDays,
            billingMonthsAfterTermination = request.billingMonthsAfterTermination,
        ).normalized()
    }

    private fun today(): LocalDate = LocalDate.ofInstant(clock.instant(), KST)

    companion object {

        private val KST: ZoneId = ZoneId.of("Asia/Seoul")
    }
}
