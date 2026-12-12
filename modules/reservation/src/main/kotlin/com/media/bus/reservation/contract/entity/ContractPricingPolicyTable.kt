package com.media.bus.reservation.contract.entity

import com.media.bus.common.entity.common.DateBaseTable
import org.jetbrains.exposed.v1.core.java.javaUUID
import org.jetbrains.exposed.v1.javatime.date

/** 계약 판매 조건 판 테이블 정의 */
object ContractPricingPolicyTable : DateBaseTable("reservation.contract_pricing_policy") {

    val effectiveFrom = date("effective_from").uniqueIndex("uq_contract_pricing_policy_effective_from")
    val shortTermSurchargeMonthly = decimal("short_term_surcharge_monthly", 15, 2)
    val shortTermMaxMonths = integer("short_term_max_months")
    val benefitMinMonths = integer("benefit_min_months")
    val benefitMaxMonths = integer("benefit_max_months")
    val freeDesignChangesPerYear = integer("free_design_changes_per_year")
    val terminationNoticeDays = integer("termination_notice_days")
    val billingMonthsAfterTermination = integer("billing_months_after_termination")
    val createdBy = javaUUID("created_by")
}
