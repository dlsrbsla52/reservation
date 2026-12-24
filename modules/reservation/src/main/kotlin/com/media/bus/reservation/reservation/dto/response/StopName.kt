package com.media.bus.reservation.reservation.dto.response

import java.util.*

/** 화면에 보여 줄 정류소 번호와 이름 (`StopLookupPort` 응답). 부킹 가능 여부와 단가가 필요하면 [StopInfo]를 쓴다 */
data class StopName(
    val id: UUID,
    val stopId: String,
    val stopName: String,
    val arsNo: String?,
)
