package com.media.bus.settlement.rate

/** 순위 없이 정류장마다 요율을 정하는 인센티브형·대행사 판매자의 요율 적용 */
object FlatRateApplier {

    /** 할증 자치구는 할증 요율, 그 밖은 기본 요율, 무상 정류장은 0% */
    fun apply(items: List<SaleItem>, rule: IncentiveRule): List<AppliedRate> {
        val baseRate = validRate(rule.baseRate)
        val premiumRate = validRate(rule.premiumRate)

        return applyEach(items) { item ->
            if (item.premiumDistrict) {
                AppliedRate(item.contractId, premiumRate, RateBasis.PREMIUM, null)
            } else {
                AppliedRate(item.contractId, baseRate, RateBasis.BASE, null)
            }
        }
    }

    /** 자치구와 관계없이 대행사 고정 요율, 무상 정류장은 0% */
    fun apply(items: List<SaleItem>, rule: AgencyRule): List<AppliedRate> {
        val rate = validRate(rule.rate)

        return applyEach(items) { item -> AppliedRate(item.contractId, rate, RateBasis.AGENCY, null) }
    }

    private fun applyEach(items: List<SaleItem>, paidRate: (SaleItem) -> AppliedRate): List<AppliedRate> {
        ensureUniqueContracts(items)
        val (free, paid) = items.partition { it.free }

        return paid.sortedWith(SaleOrder).map(paidRate) + free.sortedWith(SaleOrder).map(::freeRate)
    }
}
