package com.media.bus.stop.dto.external

import com.media.bus.stop.entity.enums.StopType
import java.math.BigDecimal

/** 형식 검사를 통과한 공공 API 정류소 한 건. 엔티티와 변경 이력은 이 값만 받는다 */
data class PublicApiStop(
    val stopId: String,
    val stopName: String,
    val xCrd: BigDecimal,
    val yCrd: BigDecimal,
    val arsNo: String?,
    val stopsType: StopType,
)
