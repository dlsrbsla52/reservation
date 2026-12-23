package com.media.bus.stop.grade.entity.enums

import com.media.bus.common.entity.common.BaseEnum

/** 정류장 단가를 어디서 가져왔는지 */
enum class UnitPriceSource(
    override val displayName: String,
) : BaseEnum {
    STOP_PRICE("정류장 예외 단가"),
    GRADE_PRICE("등급별 단가"),
    ;

    companion object {

        fun fromName(name: String): UnitPriceSource? = BaseEnum.fromName<UnitPriceSource>(name)
    }
}
