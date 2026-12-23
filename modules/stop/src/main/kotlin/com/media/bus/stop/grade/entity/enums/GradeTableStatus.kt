package com.media.bus.stop.grade.entity.enums

import com.media.bus.common.entity.common.BaseEnum

/** 등급표 상태 */
enum class GradeTableStatus(
    override val displayName: String,
) : BaseEnum {
    DRAFT("준비 중"),
    CURRENT("적용 중"),
    RETIRED("지난 등급표"),
    ;

    companion object {

        fun fromName(name: String): GradeTableStatus? = BaseEnum.fromName<GradeTableStatus>(name)
    }
}
