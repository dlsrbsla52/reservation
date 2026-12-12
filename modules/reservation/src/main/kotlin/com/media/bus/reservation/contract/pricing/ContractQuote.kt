package com.media.bus.reservation.contract.pricing

import java.math.BigDecimal
import java.util.*

/** 견적할 정류장 한 줄. 정가 월액은 판매 등급 단가(또는 예외 단가)이고 무상 줄은 판매 금액이 0이다. */
data class PriceLine(
    val stopId: UUID,
    val listMonthlyPrice: BigDecimal,
    val free: Boolean,
)

/** 정류장 한 줄의 금액. 유상 줄은 정가 합계 = (정가 월액 + 할증) × 청구 개월, 무상 줄은 정가 월액만 남기고 나머지 금액이 0이다. */
data class LineQuote(
    val stopId: UUID,
    val free: Boolean,
    val listMonthlyPrice: BigDecimal,
    val surchargeMonthly: BigDecimal,
    val discountRate: BigDecimal,
    val discountedMonthlyPrice: BigDecimal,
    val listTotal: BigDecimal,
    val saleTotal: BigDecimal,
)

/** 계약 묶음 견적. 금액은 원 단위 공급가이고 묶음 합계는 줄 합계와 같다(무상 줄은 0이라 할인액에 들어가지 않는다). */
data class ContractQuote(
    val paymentPlan: PaymentPlan,
    val billableMonths: Int,
    val bonusMonths: Int,
    val exposureMonths: Int,
    val paidStopCount: Int,
    val benefitApplied: Boolean,
    val discountRate: BigDecimal,
    val surchargeMonthly: BigDecimal,
    val freeDesignChanges: Int,
    val listTotal: BigDecimal,
    val saleTotal: BigDecimal,
    val lines: List<LineQuote>,
) {

    val discountTotal: BigDecimal get() = listTotal - saleTotal
}
