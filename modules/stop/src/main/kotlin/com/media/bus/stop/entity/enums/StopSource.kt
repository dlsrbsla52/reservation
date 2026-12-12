package com.media.bus.stop.entity.enums

import com.media.bus.common.entity.common.BaseEnum

/** 정류장 출처 Enum */
enum class StopSource(
    override val displayName: String,
) : BaseEnum {
    SEOUL_API("서울 공공 API"),
    ROUTE_FILE("노선정류소 파일"),
    MANUAL("수기 등록"),
    ;

    companion object {

        fun fromName(name: String): StopSource? = BaseEnum.fromName<StopSource>(name)
    }
}
