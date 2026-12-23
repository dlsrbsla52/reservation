package com.media.bus.stop.grade.dto

import com.media.bus.stop.grade.entity.enums.GradePriceState
import com.media.bus.stop.grade.entity.enums.SalesGrade
import com.media.bus.stop.grade.entity.enums.UnitPriceSource
import jakarta.validation.constraints.Digits
import jakarta.validation.constraints.Positive
import java.math.BigDecimal
import java.time.LocalDate
import java.time.OffsetDateTime
import java.util.*

/** 등급별 단가와 오늘(한국 날짜) 기준 상태 */
data class GradePriceView(
    val id: UUID,
    val grade: SalesGrade,
    val effectiveFrom: LocalDate,
    val monthlyPrice: BigDecimal,
    val state: GradePriceState,
    val createdBy: UUID,
    val createdAt: OffsetDateTime,
)

/** 기준일에 정류장 하나에 적용할 단가와 그 출처 */
data class StopUnitPrice(
    val stopId: UUID,
    val unitPrice: BigDecimal,
    val source: UnitPriceSource,
)

/** 등급별 단가 등록 입력. 서비스 진입점이 InputValidator로 검사한다. 금액은 0보다 큰 정수 원이고 NUMERIC(15,2)에 들어가야 한다 */
data class GradePriceCreateInput(
    @field:Positive
    @field:Digits(integer = 13, fraction = 0)
    val monthlyPrice: BigDecimal,
)
