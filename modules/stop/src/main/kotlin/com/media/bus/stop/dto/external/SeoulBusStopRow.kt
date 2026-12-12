package com.media.bus.stop.dto.external

import com.fasterxml.jackson.annotation.JsonProperty
import com.media.bus.stop.support.StopIdentity

/** 서울 열린데이터광장 busStopLocationXyInfo API 단건 행(row) DTO */
data class SeoulBusStopRow(
    @param:JsonProperty("STOPS_NO")
    val stopsNo: String,

    @param:JsonProperty("STOPS_NM")
    val stopsName: String,

    @param:JsonProperty("XCRD")
    val xCrd: String,

    @param:JsonProperty("YCRD")
    val yCrd: String,

    @param:JsonProperty("NODE_ID")
    val nodeId: String,

    @param:JsonProperty("STOPS_TYPE")
    val stopsType: String,
) {

    /** `NODE_ID`가 5자리 정류장 번호(ARS)면 그 값을, 아니면 null을 반환한다. */
    fun arsNoOrNull(): String? = nodeId.trim().takeIf(StopIdentity::isArsNo)
}
