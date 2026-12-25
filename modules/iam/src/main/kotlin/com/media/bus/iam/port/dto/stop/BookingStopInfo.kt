package com.media.bus.iam.port.dto.stop

/** 부킹 목록과 상세에 붙일 정류장 값 (`BookingStopLookupPort` 응답). 관리 대상이 아니면 grade와 regionName이 null이다 */
data class BookingStopInfo(
    val standardStopId: String,
    val xCrd: String,
    val yCrd: String,
    val grade: String?,
    val regionName: String?,
)
