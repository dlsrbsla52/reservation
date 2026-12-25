package com.media.bus.settlement.rate

import com.media.bus.common.exceptions.ServiceException
import com.media.bus.settlement.result.SettlementResult
import java.math.BigDecimal

/** 0 이상 100 이하 수수료율(%). 같은 값이면 scale도 같아 `==`로 비교할 수 있다 */
@JvmInline
value class CommissionRate private constructor(
    val percent: BigDecimal,
) {

    companion object {

        private const val MIN_SCALE = 2

        /** 범위를 확인하고 반올림 없이 소수 둘째 자리 이상으로 맞춘다 */
        fun of(percent: BigDecimal): CommissionRate {
            if (percent.signum() < 0 || percent.movePointLeft(2) > BigDecimal.ONE) {
                throw ServiceException(SettlementResult.INVALID_COMMISSION_RATE)
            }

            return CommissionRate(percent.setScale(maxOf(MIN_SCALE, percent.stripTrailingZeros().scale())))
        }
    }
}
