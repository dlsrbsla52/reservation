package com.media.bus.settlement.rate

import com.media.bus.common.entity.common.BaseEnum

/** 요율을 정하지 못해 정산을 보류한 이유 */
enum class HoldReason(
    override val displayName: String,
) : BaseEnum {
    SELLER_TYPE_MISSING("판매자 유형 없음"),
    RATE_TABLE_MISSING("요율표 없음"),
    AGENCY_RATE_MISSING("대행사 요율 없음"),
    RATE_NOT_FIXED("고정 요율 없음"),
    ;

    companion object {

        fun fromName(name: String): HoldReason? = BaseEnum.fromName<HoldReason>(name)
    }
}
