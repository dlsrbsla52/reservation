package com.media.bus.iam.admin.dto

import com.media.bus.iam.port.dto.reservation.PricingPlanTerms
import com.media.bus.iam.port.dto.reservation.PricingPolicyInfo
import io.swagger.v3.oas.annotations.media.Schema
import java.math.BigDecimal
import java.time.LocalDate
import java.time.OffsetDateTime
import java.util.*

/** 계약 판매 조건 판 응답 */
@Schema(description = "계약 판매 조건 판")
data class ContractPricingPolicyResponse(
    @param:Schema(description = "판매 조건 판 ID")
    val id: UUID,
    @param:Schema(description = "적용 시작일(KST)", example = "2027-01-01")
    val effectiveFrom: LocalDate,
    @param:Schema(
        description = "오늘(KST) 기준 상태. SCHEDULED만 삭제할 수 있다",
        allowableValues = ["SCHEDULED", "CURRENT", "SUPERSEDED"],
    )
    val state: String,
    @param:Schema(description = "단기 할증 월액(정류장당, 원, 소수 2자리)", example = "12345.00")
    val shortTermSurchargeMonthly: BigDecimal,
    @param:Schema(description = "단기 할증을 붙이는 최대 계약 개월 수. 0이면 할증 없음", example = "5")
    val shortTermMaxMonths: Int,
    @param:Schema(description = "혜택을 주는 최소 계약 개월 수", example = "12")
    val benefitMinMonths: Int,
    @param:Schema(description = "혜택을 주는 최대 계약 개월 수", example = "12")
    val benefitMaxMonths: Int,
    @param:Schema(description = "혜택 계약의 연간 무료 시안 변경 횟수", example = "3")
    val freeDesignChangesPerYear: Int,
    @param:Schema(description = "해지 희망일 전 통보 일수", example = "17")
    val terminationNoticeDays: Int,
    @param:Schema(description = "해지월 이후 청구하는 개월 수", example = "2")
    val billingMonthsAfterTermination: Int,
    @param:Schema(description = "납부 방식별 보너스 개월과 할인 구간")
    val plans: List<ContractPricingPlanTermsResponse>,
    @param:Schema(description = "등록한 관리자 회원 ID")
    val createdBy: UUID,
    @param:Schema(description = "등록 일시")
    val createdAt: OffsetDateTime,
) {

    companion object {

        fun from(info: PricingPolicyInfo) = ContractPricingPolicyResponse(
            id = info.id,
            effectiveFrom = info.effectiveFrom,
            state = info.state,
            shortTermSurchargeMonthly = info.shortTermSurchargeMonthly,
            shortTermMaxMonths = info.shortTermMaxMonths,
            benefitMinMonths = info.benefitMinMonths,
            benefitMaxMonths = info.benefitMaxMonths,
            freeDesignChangesPerYear = info.freeDesignChangesPerYear,
            terminationNoticeDays = info.terminationNoticeDays,
            billingMonthsAfterTermination = info.billingMonthsAfterTermination,
            plans = info.plans.map(ContractPricingPlanTermsResponse::from),
            createdBy = info.createdBy,
            createdAt = info.createdAt,
        )
    }
}

/** 납부 방식 하나의 보너스 개월과 할인 구간 응답 */
@Schema(description = "납부 방식별 판매 조건")
data class ContractPricingPlanTermsResponse(
    @param:Schema(description = "납부 방식", allowableValues = ["MONTHLY", "LUMP_SUM"])
    val paymentPlan: String,
    @param:Schema(description = "혜택 계약에 청구 없이 더하는 노출 개월 수", example = "3")
    val bonusMonths: Int,
    @param:Schema(description = "할인 구간. 최소 유상 정류장 수 오름차순")
    val discountTiers: List<ContractPricingDiscountTierResponse>,
) {

    companion object {

        fun from(terms: PricingPlanTerms) = ContractPricingPlanTermsResponse(
            paymentPlan = terms.paymentPlan,
            bonusMonths = terms.bonusMonths,
            discountTiers = terms.discountTiers.map { ContractPricingDiscountTierResponse(it.minPaidStops, it.discountRate) },
        )
    }
}

/** 할인 구간 응답 */
@Schema(description = "할인 구간")
data class ContractPricingDiscountTierResponse(
    @param:Schema(description = "구간이 시작되는 유상 정류장 수", example = "3")
    val minPaidStops: Int,
    @param:Schema(description = "할인율(%)", example = "3.00")
    val discountRate: BigDecimal,
)
