package com.media.bus.iam.admin.dto

import com.fasterxml.jackson.annotation.JsonProperty
import com.media.bus.iam.port.dto.stop.SimpleStopCreateRequest
import io.swagger.v3.oas.annotations.media.Schema
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Size

@Schema(description = "정류소 단건 수기 등록 요청")
data class CreateSimpleStopRequest(
    @param:Schema(description = "표준 정류소 ID (9자리 숫자). 비었거나 형식이 다르면 400 S0018", example = "110000669")
    val stopId: String,

    @field:NotBlank
    @field:Size(max = 50)
    @param:Schema(description = "정류소 이름", example = "강남역")
    val stopName: String,

    @field:NotBlank
    @field:Size(max = 50)
    @get:JsonProperty("xCrd")
    @get:Schema(description = "경도 WGS84", example = "127.0627647")
    val xCrd: String,

    @field:NotBlank
    @field:Size(max = 50)
    @get:JsonProperty("yCrd")
    @get:Schema(description = "위도 WGS84", example = "37.6472686")
    val yCrd: String,

    @param:Schema(
        description = "정류장 번호(ARS, 5자리 숫자). 생략하거나 빈 문자열·공백이면 비워 두고 앞뒤 공백은 뺀다. 형식이 다르면 400 S0019",
        example = "11833",
        nullable = true,
    )
    val arsNo: String?,

    @field:NotBlank
    @param:Schema(description = "정류소 유형", example = "ROADSIDE_TIMED")
    val stopsType: String,
) {

    /** `StopAdminPort` 입력으로 변환한다. 정류장 키의 정리·형식 검증은 stop 진입점이 하므로 받은 값을 그대로 보낸다. */
    fun toPortRequest() = SimpleStopCreateRequest(
        stopId = stopId,
        stopName = stopName,
        xCrd = xCrd,
        yCrd = yCrd,
        arsNo = arsNo,
        stopsType = stopsType,
    )
}
