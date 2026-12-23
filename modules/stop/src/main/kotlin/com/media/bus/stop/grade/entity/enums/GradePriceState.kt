package com.media.bus.stop.grade.entity.enums

import com.media.bus.common.entity.common.BaseEnum

/** 등급별 단가의 오늘(한국 날짜) 기준 상태 */
enum class GradePriceState(
    override val displayName: String,
) : BaseEnum {
    SCHEDULED("적용 예정"),
    CURRENT("적용 중"),
    SUPERSEDED("지난 단가"),
    ;

    companion object {

        fun fromName(name: String): GradePriceState? = BaseEnum.fromName<GradePriceState>(name)
    }
}
