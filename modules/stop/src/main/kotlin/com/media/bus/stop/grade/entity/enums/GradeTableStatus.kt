package com.media.bus.stop.grade.entity.enums

import com.media.bus.common.entity.common.BaseEnum

/** 등급표 상태. editable이면 줄을 올리거나 지울 수 있고, activatable이면 오류가 없을 때 적용할 수 있다 */
enum class GradeTableStatus(
    override val displayName: String,
    val editable: Boolean,
    val activatable: Boolean,
) : BaseEnum {
    DRAFT("준비 중", editable = true, activatable = true),
    CURRENT("적용 중", editable = false, activatable = true),
    RETIRED("지난 등급표", editable = false, activatable = false),
    ;

    companion object {

        fun fromName(name: String): GradeTableStatus? = BaseEnum.fromName<GradeTableStatus>(name)
    }
}
