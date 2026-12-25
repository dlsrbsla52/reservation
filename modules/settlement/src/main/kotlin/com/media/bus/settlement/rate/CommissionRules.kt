package com.media.bus.settlement.rate

import com.media.bus.common.exceptions.ServiceException
import com.media.bus.settlement.result.SettlementResult

/** 급여형 요율표: 금액이 낮은 하위 구간에 하위 요율, 나머지에 기본 요율, 할증 자치구에 할증 요율 */
data class SalariedRule(
    val baseRate: CommissionRate,
    val premiumRate: CommissionRate,
    val lowTierCount: Int,
    val lowTierRate: CommissionRate,
    val premiumCountsTowardTier: Boolean,
) {

    init {
        if (lowTierCount < 0) throw ServiceException(SettlementResult.INVALID_LOW_TIER_COUNT)
    }
}

/** 인센티브형 요율표: 할증 자치구에 할증 요율, 그 밖은 기본 요율 */
data class IncentiveRule(
    val baseRate: CommissionRate,
    val premiumRate: CommissionRate,
)

/** 대행사 고정 요율 */
data class AgencyRule(
    val rate: CommissionRate,
)
