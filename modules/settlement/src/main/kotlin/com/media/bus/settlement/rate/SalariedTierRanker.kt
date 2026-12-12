package com.media.bus.settlement.rate

/** 급여형 판매자의 한 달 판매를 금액 오름차순으로 세워 정류장별 요율을 정한다 */
object SalariedTierRanker {

    /** 순위에 든 판매(순위 순) → 순위 밖 할증 자치구 → 무상 정류장 순으로 돌려준다 */
    fun rank(items: List<SaleItem>, rule: SalariedRule): List<AppliedRate> {
        ensureUniqueContracts(items)
        val lowTierRate = validRate(rule.lowTierRate)
        val baseRate = validRate(rule.baseRate)
        val premiumRate = validRate(rule.premiumRate)
        val (free, paid) = items.partition { it.free }
        val (ranked, unranked) = paid.partition { !it.premiumDistrict || rule.premiumCountsTowardTier }
        val rankedRates = ranked.sortedWith(SaleOrder).mapIndexed { index, item ->
            val rank = index + 1

            when {
                item.premiumDistrict -> AppliedRate(item.contractId, premiumRate, RateBasis.PREMIUM, rank)
                rank <= rule.lowTierCount -> AppliedRate(item.contractId, lowTierRate, RateBasis.LOW_TIER, rank)
                else -> AppliedRate(item.contractId, baseRate, RateBasis.BASE, rank)
            }
        }
        val premiumRates = unranked.sortedWith(SaleOrder)
            .map { AppliedRate(it.contractId, premiumRate, RateBasis.PREMIUM, null) }

        return rankedRates + premiumRates + free.sortedWith(SaleOrder).map(::freeRate)
    }
}
