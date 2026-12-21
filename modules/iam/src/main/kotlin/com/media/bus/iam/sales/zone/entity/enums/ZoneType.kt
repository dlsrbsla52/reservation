package com.media.bus.iam.sales.zone.entity.enums

import com.media.bus.common.entity.common.BaseEnum

/** 판매 구역 종류 */
enum class ZoneType(
    override val displayName: String,
) : BaseEnum {
    PARTNER("파트너 구역"),
    STAFF("직원 구역"),
    COMMON("공통 구역"),
    ;

    companion object {

        fun fromName(name: String): ZoneType? = BaseEnum.fromName<ZoneType>(name)
    }
}
