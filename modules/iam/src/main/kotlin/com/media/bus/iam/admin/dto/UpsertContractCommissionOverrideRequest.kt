package com.media.bus.iam.admin.dto

import jakarta.validation.constraints.*
import java.math.BigDecimal
import java.util.*

/** 계약별 정산 비율 오버라이드 등록/수정 요청 */
data class UpsertContractCommissionOverrideRequest(
    @field:NotNull(message = "담당 영업사원 ID는 필수입니다.")
    val memberId: UUID,
    @field:NotNull(message = "정산 비율은 필수입니다.")
    @field:DecimalMin(value = "0.00", message = "정산 비율은 0% 이상이어야 합니다.")
    @field:DecimalMax(value = "100.00", message = "정산 비율은 100% 이하이어야 합니다.")
    @field:Digits(integer = 3, fraction = 2, message = "정산 비율은 소수 둘째 자리까지 입력할 수 있습니다.")
    val rate: BigDecimal,
    @field:Size(max = 500, message = "사유는 500자 이하로 입력해주세요.")
    val reason: String? = null,
)
