package com.media.bus.iam.port.dto.stop

/** 정류소 단건 등록 요청 (`StopAdminPort` 입력). `stopId`는 9자리 표준 정류소 ID, `arsNo`는 5자리 정류장 번호이거나 null */
data class SimpleStopCreateRequest(
    val stopId: String,
    val stopName: String,
    val xCrd: String,
    val yCrd: String,
    val arsNo: String?,
    val stopsType: String,
)
