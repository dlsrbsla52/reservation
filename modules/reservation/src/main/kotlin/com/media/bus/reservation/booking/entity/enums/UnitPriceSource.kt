package com.media.bus.reservation.booking.entity.enums

import com.media.bus.common.entity.common.BaseEnum

/** 확정 줄의 단가를 어디서 가져왔는지. 관리자가 넣은 값(MANUAL), 정류장 예외 단가(STOP), 등급별 단가(GRADE) */
enum class UnitPriceSource(
    override val displayName: String,
) : BaseEnum {
    MANUAL("직접 입력"),
    STOP("정류장 예외 단가"),
    GRADE("등급별 단가"),
    ;

    companion object {

        fun fromName(name: String): UnitPriceSource? = BaseEnum.fromName<UnitPriceSource>(name)
    }
}
