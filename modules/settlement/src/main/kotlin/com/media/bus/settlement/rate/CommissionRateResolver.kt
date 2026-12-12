package com.media.bus.settlement.rate

import java.math.BigDecimal

/** 판매자 유형별 정책 요율을 찾은 결과 */
sealed interface PolicyRate {

    /** 정책 요율을 찾음 */
    data class Found(
        val rate: BigDecimal,
    ) : PolicyRate

    /** 정책 요율을 정할 자료가 없음 */
    data class Missing(
        val reason: HoldReason,
    ) : PolicyRate
}

/** 계약 한 건의 수수료율 결정 결과 */
sealed interface RateResolution {

    /** 요율을 정함 */
    data class Resolved(
        val rate: BigDecimal,
        val source: RateSource,
    ) : RateResolution

    /** 요율이 없어 정산을 보류함 */
    data class OnHold(
        val reason: HoldReason,
    ) : RateResolution
}

/** 계약 오버라이드 → 정책 요율 → 보류 순서로 수수료율을 정한다. 기본 요율은 두지 않는다 */
object CommissionRateResolver {

    /** 오버라이드가 있으면 0%라도 그 값을 쓴다 */
    fun resolve(overrideRate: BigDecimal?, policyRate: PolicyRate): RateResolution {
        if (overrideRate != null) return RateResolution.Resolved(validRate(overrideRate), RateSource.OVERRIDE)

        return when (policyRate) {
            is PolicyRate.Found -> RateResolution.Resolved(validRate(policyRate.rate), RateSource.POLICY)
            is PolicyRate.Missing -> RateResolution.OnHold(policyRate.reason)
        }
    }
}
