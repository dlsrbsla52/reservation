package com.media.bus.settlement.rate

import java.math.BigDecimal
import java.math.RoundingMode

/** 공급가와 수수료율(%)로 원 단위 수수료를 계산한다 */
object CommissionAmount {

    /** 공급가 × 요율 ÷ 100을 원 단위로 맞춘다. 끝전 방식은 호출하는 쪽이 정한다 */
    fun of(
        supply: BigDecimal,
        ratePercent: BigDecimal,
        rounding: RoundingMode,
    ): BigDecimal =
        supply.multiply(validRate(ratePercent)).movePointLeft(2).setScale(0, rounding)
}
