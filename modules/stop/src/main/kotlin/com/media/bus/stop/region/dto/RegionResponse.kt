package com.media.bus.stop.region.dto

import com.media.bus.stop.region.entity.RegionEntity
import com.media.bus.stop.region.entity.RegionLevel

/** 지역 응답. parentCode는 시군구의 상위 시도 코드이고 시도는 null이다 */
data class RegionResponse(
    val code: String,
    val name: String,
    val level: RegionLevel,
    val parentCode: String?,
    val active: Boolean,
) {

    companion object {

        fun from(entity: RegionEntity) = RegionResponse(
            code = entity.code,
            name = entity.name,
            level = entity.level,
            parentCode = entity.parentCode,
            active = entity.active,
        )
    }
}
