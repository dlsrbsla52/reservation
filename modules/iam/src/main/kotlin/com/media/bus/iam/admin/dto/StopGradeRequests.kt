package com.media.bus.iam.admin.dto

import com.media.bus.iam.port.dto.stop.GradeTableRow
import com.media.bus.iam.port.dto.stop.RouteFileStopRow
import io.swagger.v3.oas.annotations.media.Schema
import jakarta.validation.constraints.NotNull
import jakarta.validation.constraints.Positive
import jakarta.validation.constraints.Size
import java.time.LocalDate

/** 노선정류소 올리기 요청. 줄 수는 stop 모듈이 확인한다(S0026) */
data class ImportRouteFileStopsRequest(
    @field:NotNull
    val rows: List<RouteFileStopRow>,
)

/** 등급표 만들기 요청 */
data class CreateGradeTableRequest(
    @param:Schema(description = "기준일(yyyy-MM-dd)")
    @field:NotNull
    val baseDate: LocalDate,
    @param:Schema(description = "올릴 줄 수")
    @field:Positive(message = "줄 수는 1 이상이어야 합니다.")
    val declaredCount: Int,
    @field:Size(max = 200, message = "메모는 200자 이하로 입력해주세요.")
    val memo: String?,
)

/** 등급표 줄 올리기 요청. 줄 수는 stop 모듈이 확인한다(S0026) */
data class AppendGradeRowsRequest(
    @field:NotNull
    val rows: List<GradeTableRow>,
)
