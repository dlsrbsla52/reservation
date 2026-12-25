package com.media.bus.reservation.reservation.dto.request

import com.media.bus.reservation.contract.entity.enums.PaymentCycle
import com.media.bus.reservation.contract.entity.enums.PaymentMethod
import com.media.bus.reservation.support.NO_NUL_PATTERN
import io.swagger.v3.oas.annotations.media.Schema
import jakarta.validation.constraints.Digits
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.NotNull
import jakarta.validation.constraints.Pattern
import jakarta.validation.constraints.Positive
import jakarta.validation.constraints.Size
import java.math.BigDecimal
import java.time.OffsetDateTime

@Schema(description = "예약 완료 및 계약 전환 요청")
data class CompleteToContractRequest(
    @field:NotBlank
    @field:Size(max = 300)
    @field:Pattern(regexp = NO_NUL_PATTERN)
    @param:Schema(description = "계약명", example = "광역버스 정류소 광고 계약")
    val contractName: String,

    @field:NotNull
    @field:Positive
    @param:Schema(description = "총 계약금액", example = "1200000.00")
    val totalAmount: BigDecimal,

    @field:Positive
    @field:Digits(integer = 13, fraction = 2)
    @param:Schema(description = "납부금액 (분할납 1회 금액)", example = "100000.00")
    val payAmount: BigDecimal?,

    @field:NotNull
    @param:Schema(description = "납부 주기 (MONTHLY / QUARTERLY / ANNUALLY)", example = "MONTHLY")
    val paymentCycle: PaymentCycle,

    @field:NotNull
    @param:Schema(description = "납부 방법 (BANK_TRANSFER / CARD / CASH)", example = "BANK_TRANSFER")
    val paymentMethod: PaymentMethod,

    @field:NotNull
    @param:Schema(description = "계약 시작일", example = "2026-04-01T00:00:00+09:00")
    val contractStartDate: OffsetDateTime,

    @field:NotNull
    @param:Schema(description = "계약이 끝나는 일시. 이 시각은 계약 기간에 들어가지 않는다", example = "2027-04-01T00:00:00+09:00")
    val contractEndDate: OffsetDateTime,

    @field:Size(max = 1000)
    @field:Pattern(regexp = NO_NUL_PATTERN)
    @param:Schema(description = "상담 완료 메모 및 계약 추가 메모", example = "정류소 조명 광고 12개월 계약 진행")
    val note: String?,
)
