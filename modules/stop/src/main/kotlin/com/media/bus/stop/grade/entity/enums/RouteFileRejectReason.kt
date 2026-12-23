package com.media.bus.stop.grade.entity.enums

import com.media.bus.common.entity.common.BaseEnum

/** 노선정류소 줄을 넣지 않은 이유 */
enum class RouteFileRejectReason(
    override val displayName: String,
) : BaseEnum {
    INVALID_STOP_ID("정류장 ID 형식이 다름"),
    INVALID_ARS_NO("정류장 코드 형식이 다름"),
    INVALID_NAME("정류장 이름이 없거나 너무 김"),
    INVALID_COORDINATE("좌표 형식이 다름"),
    ;

    companion object {

        fun fromName(name: String): RouteFileRejectReason? = BaseEnum.fromName<RouteFileRejectReason>(name)
    }
}
