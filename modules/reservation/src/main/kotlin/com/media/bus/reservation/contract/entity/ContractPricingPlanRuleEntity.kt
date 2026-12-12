package com.media.bus.reservation.contract.entity

import com.media.bus.common.entity.common.BaseEntity
import com.media.bus.common.entity.common.UuidV7
import com.media.bus.reservation.contract.pricing.PaymentPlan
import org.jetbrains.exposed.v1.core.dao.id.EntityID
import org.jetbrains.exposed.v1.dao.java.UUIDEntityClass
import java.util.*

/** 판매 조건의 납부 방식별 기간 보너스 Exposed DAO 엔티티 */
class ContractPricingPlanRuleEntity(
    id: EntityID<UUID>,
) : BaseEntity(id) {

    companion object : UUIDEntityClass<ContractPricingPlanRuleEntity>(ContractPricingPlanRuleTable) {

        /** 판의 납부 방식 하나에 보너스 개월을 저장한다. */
        fun create(
            policy: ContractPricingPolicyEntity,
            paymentPlan: PaymentPlan,
            bonusMonths: Int,
        ): ContractPricingPlanRuleEntity =
            new(UuidV7.generate()) {
                policyId = policy.id
                this.paymentPlan = paymentPlan
                this.bonusMonths = bonusMonths
            }
    }

    var policyId by ContractPricingPlanRuleTable.policyId

    var paymentPlan by ContractPricingPlanRuleTable.paymentPlan

    var bonusMonths by ContractPricingPlanRuleTable.bonusMonths
}
