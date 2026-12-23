package com.media.bus.iam.admin.dto

import com.media.bus.iam.port.dto.stop.GradeTableRow
import com.media.bus.iam.port.dto.stop.RouteFileStopRow
import io.swagger.v3.oas.annotations.media.Schema
import jakarta.validation.constraints.NotNull
import jakarta.validation.constraints.Positive
import jakarta.validation.constraints.Size
import java.math.BigDecimal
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

/** 등급별 단가 등록 요청. 등급 이름, 시작일, 금액의 규칙은 stop 모듈이 확인한다 */
data class CreateGradePriceRequest(
    @param:Schema(description = "등급(SSA|SA|A|B)")
    @field:NotNull
    val grade: String,
    @param:Schema(description = "적용 시작일(yyyy-MM-dd). 오늘(한국 날짜)부터")
    @field:NotNull
    val effectiveFrom: LocalDate,
    @param:Schema(description = "월 단가(원). 0보다 큰 정수 원")
    @field:NotNull
    val monthlyPrice: BigDecimal,
)
