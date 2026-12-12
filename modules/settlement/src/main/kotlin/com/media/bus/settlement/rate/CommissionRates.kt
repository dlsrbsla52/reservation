package com.media.bus.settlement.rate

import com.media.bus.common.exceptions.ServiceException
import com.media.bus.settlement.result.SettlementResult
import java.math.BigDecimal
import java.util.*

private const val RATE_SCALE = 2

/** 수수료율(%)이 0 이상 100 이하인지 확인하고, 같은 값이면 scale도 같도록 반올림 없이 소수 둘째 자리 이상으로 맞춘다 */
internal fun validRate(rate: BigDecimal): BigDecimal {
    if (rate.signum() < 0 || rate.movePointLeft(2) > BigDecimal.ONE) {
        throw ServiceException(SettlementResult.INVALID_COMMISSION_RATE)
    }

    return rate.setScale(maxOf(RATE_SCALE, rate.stripTrailingZeros().scale()))
}

/** 직원 판매자 유형별 요율표 */
sealed interface StaffRateRule {

    val sellerType: SellerType
    val baseRate: BigDecimal
    val premiumRate: BigDecimal
}

/** 급여형 요율표: 금액이 낮은 하위 구간에 하위 요율, 나머지에 기본 요율, 할증 자치구에 할증 요율 */
data class SalariedRule(
    override val baseRate: BigDecimal,
    override val premiumRate: BigDecimal,
    val lowTierCount: Int,
    val lowTierRate: BigDecimal,
    val premiumCountsTowardTier: Boolean,
) : StaffRateRule {

    override val sellerType: SellerType get() = SellerType.SALARIED

    init {
        validRate(baseRate)
        validRate(premiumRate)
        validRate(lowTierRate)
        if (lowTierCount < 0) throw ServiceException(SettlementResult.INVALID_LOW_TIER_COUNT)
    }
}

/** 인센티브형 요율표: 할증 자치구에 할증 요율, 그 밖은 기본 요율 */
data class IncentiveRule(
    override val baseRate: BigDecimal,
    override val premiumRate: BigDecimal,
) : StaffRateRule {

    override val sellerType: SellerType get() = SellerType.INCENTIVE

    init {
        validRate(baseRate)
        validRate(premiumRate)
    }
}

/** 대행사 고정 요율 */
data class AgencyRule(
    val rate: BigDecimal,
) {

    init {
        validRate(rate)
    }
}

/** 판매 한 건에 정한 정책 요율(scale 2 이상으로 맞춤). 급여형 순위에 들지 않았거나 순위가 없는 유형이면 rank는 null */
data class AppliedRate(
    val contractId: UUID,
    val rate: BigDecimal,
    val basis: RateBasis,
    val rank: Int?,
)
