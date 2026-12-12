package com.media.bus.reservation.contract.entity

import com.media.bus.common.entity.common.DateBaseEntity
import com.media.bus.common.entity.common.UuidV7
import com.media.bus.reservation.contract.pricing.PricingRule
import org.jetbrains.exposed.v1.core.dao.id.EntityID
import org.jetbrains.exposed.v1.dao.java.UUIDEntityClass
import java.time.LocalDate
import java.util.*

/** 계약 판매 조건 판 Exposed DAO 엔티티 */
class ContractPricingPolicyEntity(
    id: EntityID<UUID>,
) : DateBaseEntity(id, ContractPricingPolicyTable) {

    companion object : UUIDEntityClass<ContractPricingPolicyEntity>(ContractPricingPolicyTable) {

        /** 적용 시작일과 판매 조건 스냅샷으로 판을 만든다. 납부 방식별 보너스·할인 구간은 따로 저장한다. */
        fun create(
            effectiveFrom: LocalDate,
            rule: PricingRule,
            createdBy: UUID,
        ): ContractPricingPolicyEntity =
            new(UuidV7.generate()) {
                this.effectiveFrom = effectiveFrom
                shortTermSurchargeMonthly = rule.shortTermSurchargeMonthly
                shortTermMaxMonths = rule.shortTermMaxMonths
                benefitMinMonths = rule.benefitMinMonths
                benefitMaxMonths = rule.benefitMaxMonths
                freeDesignChangesPerYear = rule.freeDesignChangesPerYear
                terminationNoticeDays = rule.terminationNoticeDays
                billingMonthsAfterTermination = rule.billingMonthsAfterTermination
                this.createdBy = createdBy
            }
    }

    var effectiveFrom by ContractPricingPolicyTable.effectiveFrom

    var shortTermSurchargeMonthly by ContractPricingPolicyTable.shortTermSurchargeMonthly

    var shortTermMaxMonths by ContractPricingPolicyTable.shortTermMaxMonths

    var benefitMinMonths by ContractPricingPolicyTable.benefitMinMonths

    var benefitMaxMonths by ContractPricingPolicyTable.benefitMaxMonths

    var freeDesignChangesPerYear by ContractPricingPolicyTable.freeDesignChangesPerYear

    var terminationNoticeDays by ContractPricingPolicyTable.terminationNoticeDays

    var billingMonthsAfterTermination by ContractPricingPolicyTable.billingMonthsAfterTermination

    var createdBy by ContractPricingPolicyTable.createdBy
}
