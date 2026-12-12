package com.media.bus.reservation.contract.entity

import com.media.bus.common.entity.common.BaseEntity
import com.media.bus.common.entity.common.UuidV7
import com.media.bus.reservation.contract.pricing.DiscountTier
import com.media.bus.reservation.contract.pricing.PaymentPlan
import org.jetbrains.exposed.v1.core.dao.id.EntityID
import org.jetbrains.exposed.v1.dao.java.UUIDEntityClass
import java.util.*

/** 판매 조건의 납부 방식별 할인 구간 Exposed DAO 엔티티 */
class ContractPricingDiscountTierEntity(
    id: EntityID<UUID>,
) : BaseEntity(id) {

    companion object : UUIDEntityClass<ContractPricingDiscountTierEntity>(ContractPricingDiscountTierTable) {

        /** 판의 납부 방식 하나에 할인 구간 하나를 저장한다. */
        fun create(
            policy: ContractPricingPolicyEntity,
            paymentPlan: PaymentPlan,
            tier: DiscountTier,
        ): ContractPricingDiscountTierEntity =
            new(UuidV7.generate()) {
                policyId = policy.id
                this.paymentPlan = paymentPlan
                minPaidStops = tier.minPaidStops
                discountRate = tier.rate
            }
    }

    var policyId by ContractPricingDiscountTierTable.policyId

    var paymentPlan by ContractPricingDiscountTierTable.paymentPlan

    var minPaidStops by ContractPricingDiscountTierTable.minPaidStops

    var discountRate by ContractPricingDiscountTierTable.discountRate
}
