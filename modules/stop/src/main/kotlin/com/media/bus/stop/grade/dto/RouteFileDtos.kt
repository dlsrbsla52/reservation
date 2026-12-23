package com.media.bus.stop.grade.dto

import com.media.bus.stop.grade.entity.enums.RouteFileRejectReason

/** 노선정류소 파일의 한 줄. 파일 값 그대로라 비어 있을 수 있다 */
data class RouteFileStopRow(
    val stopId: String?,
    val arsNo: String?,
    val stopName: String?,
    val xCrd: String?,
    val yCrd: String?,
)

/** 넣지 않은 줄과 이유 */
data class RouteFileRejectedRow(
    val stopId: String?,
    val reason: RouteFileRejectReason,
)

/** 노선정류소 넣기 결과 */
data class RouteFileImportResult(
    val insertedCount: Int,
    val existingCount: Int,
    val rejected: List<RouteFileRejectedRow>,
)
