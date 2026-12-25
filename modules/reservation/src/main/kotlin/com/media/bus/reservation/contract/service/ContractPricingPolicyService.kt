package com.media.bus.reservation.contract.service

import com.media.bus.common.exceptions.BusinessException
import com.media.bus.common.exceptions.ServiceException
import com.media.bus.common.persistence.SQLSTATE_UNIQUE_VIOLATION
import com.media.bus.common.persistence.flushTranslating
import com.media.bus.common.result.type.CommonResult
import com.media.bus.reservation.contract.dto.response.ContractPricingPolicyView
import com.media.bus.reservation.contract.dto.response.EffectivePricingRule
import com.media.bus.reservation.contract.entity.ContractPricingDiscountTierEntity
import com.media.bus.reservation.contract.entity.ContractPricingPlanRuleEntity
import com.media.bus.reservation.contract.entity.ContractPricingPolicyEntity
import com.media.bus.reservation.contract.pricing.DiscountTier
import com.media.bus.reservation.contract.pricing.PlanTerms
import com.media.bus.reservation.contract.pricing.PricingPolicyState
import com.media.bus.reservation.contract.pricing.PricingRule
import com.media.bus.reservation.contract.repository.ContractPricingPolicyRepository
import com.media.bus.reservation.contract.result.ContractResult
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Isolation
import org.springframework.transaction.annotation.Transactional
import java.time.LocalDate
import java.util.*

/** 계약 판매 조건 판의 조회·저장(트랜잭션 경계) */
@Service
class ContractPricingPolicyService(
    private val repository: ContractPricingPolicyRepository,
) {

    private val log = LoggerFactory.getLogger(javaClass)

    /** 기준일에 적용되는 판매 조건을 찾는다. 적용 시작일이 기준일 이하인 판이 없으면 409다. */
    @Transactional(readOnly = true)
    fun findRuleEffectiveOn(date: LocalDate): EffectivePricingRule {
        val policy = repository.findEffectiveOn(date)
            ?: throw BusinessException(ContractResult.PRICING_POLICY_NOT_EFFECTIVE)

        return EffectivePricingRule(policy.id.value, policy.effectiveFrom, rulesOf(listOf(policy)).getValue(policy.id.value))
    }

    /** 모든 판을 적용 시작일이 늦은 순으로 오늘 기준 상태와 함께 조회한다. 읽는 도중 판이 지워져도 온전하도록 한 스냅숏으로 읽는다. */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    fun findAll(today: LocalDate): List<ContractPricingPolicyView> {
        val policies = repository.findAll()
        val rules = rulesOf(policies)
        val currentId = policies.firstOrNull { !it.effectiveFrom.isAfter(today) }?.id?.value

        return policies.map { policy ->
            val state = when {
                policy.effectiveFrom.isAfter(today) -> PricingPolicyState.SCHEDULED
                policy.id.value == currentId -> PricingPolicyState.CURRENT
                else -> PricingPolicyState.SUPERSEDED
            }
            view(policy, state, rules.getValue(policy.id.value))
        }
    }

    /** 내일 이후에 적용할 새 판을 저장한다. 같은 적용 시작일의 판이 있으면 409다. */
    @Transactional
    fun create(
        effectiveFrom: LocalDate,
        rule: PricingRule,
        createdBy: UUID,
        today: LocalDate,
    ): ContractPricingPolicyView {
        if (!effectiveFrom.isAfter(today)) {
            throw BusinessException(ContractResult.PRICING_POLICY_INVALID_EFFECTIVE_FROM)
        }

        if (repository.existsByEffectiveFrom(effectiveFrom)) {
            throw BusinessException(ContractResult.PRICING_POLICY_DUPLICATE_EFFECTIVE_FROM)
        }

        val policy = ContractPricingPolicyEntity.create(effectiveFrom, rule, createdBy)
        rule.planTerms.forEach { (plan, terms) ->
            ContractPricingPlanRuleEntity.create(policy, plan, terms.bonusMonths)
            terms.discountTiers.forEach { ContractPricingDiscountTierEntity.create(policy, plan, it) }
        }
        flushTranslating(SQLSTATE_UNIQUE_VIOLATION) {
            BusinessException(ContractResult.PRICING_POLICY_DUPLICATE_EFFECTIVE_FROM)
        }
        log.info("[ContractPricingPolicyService] 판매 조건 등록: policyId={}, effectiveFrom={}", policy.id.value, effectiveFrom)

        return view(policy, PricingPolicyState.SCHEDULED, rule)
    }

    /** 아직 적용이 시작되지 않은 판을 지운다. 오늘은 판을 잠근 뒤에 정하고, 적용이 시작된 판은 409다. */
    @Transactional
    fun delete(policyId: UUID, today: () -> LocalDate): ContractPricingPolicyView {
        val policy = repository.findByIdForUpdate(policyId)
            ?: throw BusinessException(ContractResult.PRICING_POLICY_NOT_FOUND)

        if (!policy.effectiveFrom.isAfter(today())) {
            throw BusinessException(ContractResult.PRICING_POLICY_ALREADY_EFFECTIVE)
        }

        val deleted = view(policy, PricingPolicyState.SCHEDULED, rulesOf(listOf(policy)).getValue(policyId))
        repository.delete(policyId)
        log.info("[ContractPricingPolicyService] 판매 조건 삭제: policyId={}, effectiveFrom={}", policyId, deleted.effectiveFrom)

        return deleted
    }

    private fun rulesOf(policies: List<ContractPricingPolicyEntity>): Map<UUID, PricingRule> {
        val ids = policies.map { it.id.value }
        val bonusByPolicy = repository.findPlanRules(ids).groupBy { it.policyId.value }
        val tiersByPolicy = repository.findDiscountTiers(ids).groupBy { it.policyId.value }

        return policies.associate { policy ->
            val id = policy.id.value
            val tiers = tiersByPolicy[id].orEmpty().groupBy({ it.paymentPlan }, { DiscountTier(it.minPaidStops, it.discountRate) })
            val planTerms = bonusByPolicy[id].orEmpty().associate {
                it.paymentPlan to PlanTerms(it.bonusMonths, tiers[it.paymentPlan].orEmpty())
            }
            id to restore(id) {
                PricingRule(
                    planTerms = planTerms,
                    shortTermSurchargeMonthly = policy.shortTermSurchargeMonthly,
                    shortTermMaxMonths = policy.shortTermMaxMonths,
                    benefitMinMonths = policy.benefitMinMonths,
                    benefitMaxMonths = policy.benefitMaxMonths,
                    freeDesignChangesPerYear = policy.freeDesignChangesPerYear,
                    terminationNoticeDays = policy.terminationNoticeDays,
                    billingMonthsAfterTermination = policy.billingMonthsAfterTermination,
                )
            }
        }
    }

    /** 저장된 판이 입력 검증을 통과하지 못하면 요청 잘못(400)이 아니라 데이터 문제(500)로 바꾸고 판 ID를 남긴다. */
    private fun restore(policyId: UUID, build: () -> PricingRule): PricingRule =
        try {
            build()
        } catch (e: BusinessException) {
            log.error("[ContractPricingPolicyService] 저장된 판매 조건이 검증을 통과하지 못함: policyId={}, result={}", policyId, e.result)
            throw ServiceException(CommonResult.SERVICE_ERROR, e)
        }

    private fun view(
        policy: ContractPricingPolicyEntity,
        state: PricingPolicyState,
        rule: PricingRule,
    ) =
        ContractPricingPolicyView(
            id = policy.id.value,
            effectiveFrom = policy.effectiveFrom,
            state = state,
            rule = rule,
            createdBy = policy.createdBy,
            createdAt = policy.createdAt,
        )
}
