package com.media.bus.stop.grade.entity.enums

import com.media.bus.common.entity.common.BaseEnum

/** 정류장 판매 등급 */
enum class SalesGrade(
    override val displayName: String,
) : BaseEnum {
    SSA("SSA"),
    SA("SA"),
    A("A"),
    B("B"),
    ;

    companion object {

        fun fromName(name: String): SalesGrade? = BaseEnum.fromName<SalesGrade>(name)
    }
}
