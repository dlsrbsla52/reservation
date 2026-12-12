package com.media.bus.iam.sales.dto

import com.media.bus.iam.sales.entity.SellerTypePeriodEntity
import com.media.bus.iam.sales.entity.enums.SellerType
import io.swagger.v3.oas.annotations.media.Schema
import jakarta.validation.constraints.NotNull
import jakarta.validation.constraints.Size
import java.time.LocalDate
import java.time.OffsetDateTime
import java.util.*

/** 판매자 유형 기간 등록 요청. 열린 이전 기간은 새 시작일 전날로 끝난다 */
data class CreateSellerTypePeriodRequest(
    @param:Schema(description = "판매자 유형 (SALARIED | INCENTIVE)")
    @field:NotNull(message = "판매자 유형을 선택해주세요.")
    val sellerType: SellerType,
    @param:Schema(description = "적용 시작일(yyyy-MM-dd, 한국 날짜 이번 달 1일 이후, 포함)")
    @field:NotNull(message = "적용 시작일을 입력해주세요.")
    val effectiveFrom: LocalDate,
    @param:Schema(description = "적용 종료일(포함). 생략하면 다음 기간이 들어올 때까지 계속된다")
    val effectiveTo: LocalDate?,
    @param:Schema(description = "등록 사유(500자 이하)")
    @field:Size(max = 500, message = "사유는 500자 이하로 입력해주세요.")
    val reason: String?,
)

/** 판매자 유형 기간 응답 */
data class SellerTypePeriodResponse(
    val id: UUID,
    val memberId: UUID,
    val sellerType: SellerType,
    val effectiveFrom: LocalDate,
    val effectiveTo: LocalDate?,
    val reason: String?,
    val createdBy: UUID,
    val createdAt: OffsetDateTime,
) {
    companion object {
        fun from(entity: SellerTypePeriodEntity) = SellerTypePeriodResponse(
            id = entity.id.value,
            memberId = entity.memberId,
            sellerType = entity.sellerType,
            effectiveFrom = entity.effectiveFrom,
            effectiveTo = entity.effectiveTo,
            reason = entity.reason,
            createdBy = entity.createdBy,
            createdAt = entity.createdAt,
        )
    }
}

/** 판매자 유형 기간 등록 결과. previous는 자동으로 끝낸 이전 기간의 바뀌기 전 값이다 */
data class SellerTypePeriodChange(
    val previous: SellerTypePeriodResponse?,
    val closedPreviousTo: LocalDate?,
    val created: SellerTypePeriodResponse,
)

/** 판매자 유형 기간 취소 결과. reopenedBefore·reopened는 취소한 기간이 자동으로 끝냈던 이전 기간의 되돌리기 전후 값이다 */
data class SellerTypePeriodCancellation(
    val cancelled: SellerTypePeriodResponse,
    val reopenedBefore: SellerTypePeriodResponse?,
    val reopened: SellerTypePeriodResponse?,
)

/** 판매자 유형 기간 취소 응답. reopened는 종료일을 다시 비운 이전 기간이다(없으면 null) */
data class SellerTypePeriodCancelResponse(
    val cancelled: SellerTypePeriodResponse,
    val reopened: SellerTypePeriodResponse?,
)
