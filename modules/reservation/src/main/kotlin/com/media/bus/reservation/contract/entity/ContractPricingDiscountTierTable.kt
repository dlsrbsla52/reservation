package com.media.bus.reservation.contract.entity

import com.media.bus.common.entity.common.BaseTable
import com.media.bus.reservation.contract.pricing.PaymentPlan
import org.jetbrains.exposed.v1.core.ReferenceOption

/** 판매 조건의 납부 방식별 할인 구간 테이블 정의 */
object ContractPricingDiscountTierTable : BaseTable("reservation.contract_pricing_discount_tier") {

    val policyId = reference(
        "policy_id",
        ContractPricingPolicyTable,
        onDelete = ReferenceOption.CASCADE,
        fkName = "fk_contract_pricing_discount_tier_policy",
    )
    val paymentPlan = enumerationByName<PaymentPlan>("payment_plan", 20)
    val minPaidStops = integer("min_paid_stops")
    val discountRate = decimal("discount_rate", 5, 2)

    init {
        uniqueIndex("uq_contract_pricing_discount_tier_policy_plan_min", policyId, paymentPlan, minPaidStops)
    }
}
