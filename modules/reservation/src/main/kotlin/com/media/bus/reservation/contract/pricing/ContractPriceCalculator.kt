package com.media.bus.reservation.contract.pricing

import com.media.bus.common.exceptions.BusinessException
import com.media.bus.reservation.contract.result.ContractResult
import java.math.BigDecimal
import java.math.RoundingMode
import java.util.*

/** 판매 조건으로 계약 묶음 금액을 계산하는 순수 계산기. 생성·견적·해지·입금 배분이 모두 이 계산을 쓴다. */
object ContractPriceCalculator {

    const val MAX_TERM_MONTHS = 120

    private const val MONTHS_PER_YEAR = 12
    private const val RATE_SCALE = 2
    private val HUNDRED = BigDecimal(100)

    /** 납부 방식·청구 개월·정류장 줄로 묶음 합계와 정류장별 금액을 계산한다. 할인 후 월 금액은 원 미만을 버린다. */
    fun quote(
        rule: PricingRule,
        plan: PaymentPlan,
        termMonths: Int,
        lines: List<PriceLine>,
    ): ContractQuote {
        if (termMonths !in 1..MAX_TERM_MONTHS) {
            throw BusinessException(ContractResult.CONTRACT_INVALID_TERM_MONTHS)
        }

        if (lines.any { it.listMonthlyPrice.signum() <= 0 || !PricingRule.isWholeWon(it.listMonthlyPrice) }) {
            throw BusinessException(ContractResult.CONTRACT_INVALID_LIST_PRICE)
        }

        val paidStopCount = lines.count { !it.free }

        if (paidStopCount == 0) {
            throw BusinessException(ContractResult.CONTRACT_PAID_STOP_REQUIRED)
        }

        val terms = rule.termsOf(plan)
        val benefitApplied = rule.benefitApplies(termMonths)
        val discountRate = (if (benefitApplied) terms.discountRateFor(paidStopCount) else BigDecimal.ZERO).setScale(RATE_SCALE)
        val bonusMonths = if (benefitApplied) terms.bonusMonths else 0
        val surchargeMonthly = (if (rule.surchargeApplies(termMonths)) rule.shortTermSurchargeMonthly else BigDecimal.ZERO).setScale(0)
        val billableMonths = termMonths.toBigDecimal()

        val lineQuotes = lines.map { line ->
            val listMonthlyPrice = line.listMonthlyPrice.setScale(0)

            if (line.free) {
                freeLine(line.stopId, listMonthlyPrice)
            } else {
                val monthlyListWithSurcharge = listMonthlyPrice + surchargeMonthly
                val discountedMonthlyPrice = discount(monthlyListWithSurcharge, discountRate)
                LineQuote(
                    stopId = line.stopId,
                    free = false,
                    listMonthlyPrice = listMonthlyPrice,
                    surchargeMonthly = surchargeMonthly,
                    discountRate = discountRate,
                    discountedMonthlyPrice = discountedMonthlyPrice,
                    listTotal = monthlyListWithSurcharge * billableMonths,
                    saleTotal = discountedMonthlyPrice * billableMonths,
                )
            }
        }

        return ContractQuote(
            paymentPlan = plan,
            billableMonths = termMonths,
            bonusMonths = bonusMonths,
            exposureMonths = termMonths + bonusMonths,
            paidStopCount = paidStopCount,
            benefitApplied = benefitApplied,
            discountRate = discountRate,
            surchargeMonthly = surchargeMonthly,
            freeDesignChanges = if (benefitApplied) rule.freeDesignChangesPerYear * contractYears(termMonths) else 0,
            listTotal = lineQuotes.sumOf { it.listTotal },
            saleTotal = lineQuotes.sumOf { it.saleTotal },
            lines = lineQuotes,
        )
    }

    private fun freeLine(stopId: UUID, listMonthlyPrice: BigDecimal) = LineQuote(
        stopId = stopId,
        free = true,
        listMonthlyPrice = listMonthlyPrice,
        surchargeMonthly = BigDecimal.ZERO,
        discountRate = BigDecimal.ZERO.setScale(RATE_SCALE),
        discountedMonthlyPrice = BigDecimal.ZERO,
        listTotal = BigDecimal.ZERO,
        saleTotal = BigDecimal.ZERO,
    )

    private fun discount(monthlyPrice: BigDecimal, rate: BigDecimal): BigDecimal =
        (monthlyPrice * (HUNDRED - rate)).divide(HUNDRED, 0, RoundingMode.DOWN)

    private fun contractYears(termMonths: Int): Int = (termMonths + MONTHS_PER_YEAR - 1) / MONTHS_PER_YEAR
}
