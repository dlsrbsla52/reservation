package com.media.bus.settlement.rate

import com.media.bus.common.entity.common.BaseEnum

/** 정책 요율을 정한 근거 */
enum class RateBasis(
    override val displayName: String,
) : BaseEnum {
    LOW_TIER("하위 구간"),
    BASE("기본"),
    PREMIUM("할증 자치구"),
    AGENCY("대행사 고정"),
    FREE("무상 정류장"),
    ;

    companion object {

        fun fromName(name: String): RateBasis? = BaseEnum.fromName<RateBasis>(name)
    }
}
