package com.media.bus.reservation.contract.dto.response

import com.media.bus.reservation.contract.pricing.PricingPolicyState
import com.media.bus.reservation.contract.pricing.PricingRule
import java.time.LocalDate
import java.time.OffsetDateTime
import java.util.*

/** 관리자에게 보여 주는 판매 조건 판 */
data class ContractPricingPolicyView(
    val id: UUID,
    val effectiveFrom: LocalDate,
    val state: PricingPolicyState,
    val rule: PricingRule,
    val createdBy: UUID,
    val createdAt: OffsetDateTime,
)

/** 기준일에 적용되는 판매 조건. 계약은 판 ID와 함께 이 값을 스냅샷으로 남긴다 */
data class EffectivePricingRule(
    val policyId: UUID,
    val effectiveFrom: LocalDate,
    val rule: PricingRule,
)
