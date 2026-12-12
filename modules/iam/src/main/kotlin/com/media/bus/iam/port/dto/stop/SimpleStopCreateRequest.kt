package com.media.bus.iam.port.dto.stop

/** 정류소 단건 등록 요청 (`StopAdminPort` 입력). `stopId`·`arsNo`는 관리자가 보낸 값 그대로이고 정리·형식 검증은 stop 진입점이 한다 */
data class SimpleStopCreateRequest(
    val stopId: String,
    val stopName: String,
    val xCrd: String,
    val yCrd: String,
    val arsNo: String?,
    val stopsType: String,
)
