package com.media.bus.reservation.contract.entity

import com.media.bus.common.entity.common.BaseTable
import com.media.bus.reservation.contract.pricing.PaymentPlan
import org.jetbrains.exposed.v1.core.ReferenceOption

/** 판매 조건의 납부 방식별 기간 보너스 테이블 정의 */
object ContractPricingPlanRuleTable : BaseTable("reservation.contract_pricing_plan_rule") {

    val policyId = reference(
        "policy_id",
        ContractPricingPolicyTable,
        onDelete = ReferenceOption.CASCADE,
        fkName = "fk_contract_pricing_plan_rule_policy",
    )
    val paymentPlan = enumerationByName<PaymentPlan>("payment_plan", 20)
    val bonusMonths = integer("bonus_months")

    init {
        uniqueIndex("uq_contract_pricing_plan_rule_policy_plan", policyId, paymentPlan)
    }
}
