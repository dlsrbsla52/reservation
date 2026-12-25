package com.media.bus.settlement.rate

import java.math.BigDecimal
import java.util.*

/** 판매 한 건에 정한 정책 요율. 급여형 순위에 들지 않았거나 순위가 없는 유형이면 rank는 null */
data class AppliedRate(
    val contractId: UUID,
    val rate: CommissionRate,
    val basis: RateBasis,
    val rank: Int?,
)

/** 무상 정류장의 0% 요율 */
internal fun freeRate(item: SaleItem): AppliedRate =
    AppliedRate(item.contractId, CommissionRate.of(BigDecimal.ZERO), RateBasis.FREE, null)
