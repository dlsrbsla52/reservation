package com.media.bus.settlement.rate

import com.media.bus.common.exceptions.ServiceException
import com.media.bus.settlement.result.SettlementResult
import java.math.BigDecimal
import java.time.OffsetDateTime
import java.util.*

/** 요율을 정할 판매 한 건(정류장별 계약)과 그 정류장의 할인 후 월 금액 */
data class SaleItem(
    val contractId: UUID,
    val signedAt: OffsetDateTime,
    val monthlyAmount: BigDecimal,
    val premiumDistrict: Boolean,
    val free: Boolean,
) {

    init {
        if (monthlyAmount.signum() < 0) throw ServiceException(SettlementResult.INVALID_SALE_AMOUNT)
    }
}

/** 할인 후 월 금액 오름차순(scale 무시) → 체결 시각 → 계약 ID 문자열 순 */
internal object SaleOrder : Comparator<SaleItem> by compareBy<SaleItem>({ it.monthlyAmount })
    .then(Comparator.comparing(SaleItem::signedAt, OffsetDateTime.timeLineOrder()))
    .thenBy({ it.contractId.toString() })

/** 한 계약이 두 번 들어오면 순위가 입력 순서에 따라 달라지므로 거절한다 */
internal fun ensureUniqueContracts(items: List<SaleItem>) {
    if (items.distinctBy { it.contractId }.size != items.size) {
        throw ServiceException(SettlementResult.DUPLICATE_SALE_CONTRACT)
    }
}

/** 무상 정류장의 0% 요율 */
internal fun freeRate(item: SaleItem): AppliedRate =
    AppliedRate(item.contractId, validRate(BigDecimal.ZERO), RateBasis.FREE, null)
