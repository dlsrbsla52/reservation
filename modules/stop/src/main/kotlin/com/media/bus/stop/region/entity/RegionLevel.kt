package com.media.bus.stop.region.entity

import com.media.bus.common.entity.common.BaseEnum

/** 지역 단계. 시도는 법정동코드 앞 2자리, 시군구(시·군·자치구)는 앞 5자리다 */
enum class RegionLevel(
    override val displayName: String,
) : BaseEnum {
    SIDO("시도"),
    SIGUNGU("시군구"),
    ;

    companion object {

        fun fromName(name: String): RegionLevel? = BaseEnum.fromName<RegionLevel>(name)
    }
}
