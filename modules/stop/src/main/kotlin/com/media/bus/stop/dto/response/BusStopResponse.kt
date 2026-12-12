package com.media.bus.stop.dto.response

import com.fasterxml.jackson.annotation.JsonProperty
import com.media.bus.stop.entity.StopEntity
import io.swagger.v3.oas.annotations.media.Schema
import java.math.BigDecimal
import java.time.OffsetDateTime
import java.util.*

/** 버스 정류장 응답 DTO */
@Schema(description = "버스 정류장 데이터")
data class BusStopResponse(
    @get:Schema(description = "아이디 PK", example = "ac130005-9cf0-14ae-819c-f08586140000")
    val id: UUID,

    @get:Schema(description = "표준 정류소 ID (9자리 숫자)", example = "110000669")
    val stopId: String,

    @get:Schema(description = "정류소 이름 (STOPS_NM)", example = "중계역")
    val stopName: String,

    @get:JsonProperty("xCrd")
    @get:Schema(description = "경도 WGS84 (XCRD)", example = "127.0627647")
    val xCrd: String,

    @get:JsonProperty("yCrd")
    @get:Schema(description = "위도 WGS84 (YCRD)", example = "37.6472686")
    val yCrd: String,

    @get:Schema(
        description = "정류장 번호(ARS, 5자리). 겹칠 수 있다. 수기 등록 정류소는 null일 수 있다",
        example = "11833",
        nullable = true,
    )
    val arsNo: String?,

    @get:Schema(description = "정류소 유형 (STOPS_TYPE)", example = "가로변시간")
    val stopsType: String,

    @get:Schema(description = "생성일시", example = "2026-03-15 08:03:28.405709 +00:00")
    val createdAt: OffsetDateTime,

    @get:Schema(description = "수정일시", example = "2026-03-15 08:03:28.405709 +00:00")
    val updatedAt: OffsetDateTime,

    @get:Schema(
        description = "정류소 현재 단가. 단가 미등록 정류소는 null (0원과 구분됨)",
        example = "1500.00",
        nullable = true,
    )
    val unitPrice: BigDecimal? = null,
) {

    companion object {

        /** StopEntity -> BusStopResponse 변환 팩토리. */
        fun of(stop: StopEntity, unitPrice: BigDecimal? = null): BusStopResponse = BusStopResponse(
            id = stop.id.value,
            stopId = stop.stopId,
            stopName = stop.stopName,
            xCrd = stop.xCrd.toPlainString(),
            yCrd = stop.yCrd.toPlainString(),
            arsNo = stop.arsNo,
            stopsType = stop.stopsType.name,
            createdAt = stop.createdAt,
            updatedAt = stop.updatedAt,
            unitPrice = unitPrice,
        )
    }
}
