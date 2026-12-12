package com.media.bus.settlement.rate

import com.media.bus.common.entity.common.BaseEnum

/** 확정 요율의 출처 */
enum class RateSource(
    override val displayName: String,
) : BaseEnum {
    OVERRIDE("계약별 오버라이드"),
    POLICY("판매자 유형별 정책 요율"),
    ;

    companion object {

        fun fromName(name: String): RateSource? = BaseEnum.fromName<RateSource>(name)
    }
}
