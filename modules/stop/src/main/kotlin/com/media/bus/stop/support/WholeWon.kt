package com.media.bus.stop.support

import java.math.BigDecimal

/** 정류장별 단가와 등급별 단가가 같이 쓰는 금액 규칙 */
object WholeWon {

    private const val MAX_INTEGER_DIGITS = 13L

    /** 0보다 크고, 끝의 0을 뗀 뒤 소수가 없고, 정수 부분이 13자리 이하면 true다 */
    fun isValid(price: BigDecimal): Boolean {
        val integerDigits = price.precision().toLong() - price.scale()

        return price.signum() > 0 && integerDigits in 1..MAX_INTEGER_DIGITS && price.stripTrailingZeros().scale() <= 0
    }
}
