package com.media.bus.iam.admin.dto

import com.media.bus.common.exceptions.BusinessException
import com.media.bus.common.result.type.CommonResult
import com.media.bus.iam.port.dto.reservation.CreatePricingPolicyRequest
import com.media.bus.iam.port.dto.reservation.PricingDiscountTier
import com.media.bus.iam.port.dto.reservation.PricingPlanTerms
import io.swagger.v3.oas.annotations.media.Schema
import java.math.BigDecimal
import java.time.LocalDate

/** 계약 판매 조건 판 등록 요청. 값 범위와 구간 규칙은 reservation 모듈이 검사한다 */
@Schema(description = "계약 판매 조건 판 등록 요청")
data class CreateContractPricingPolicyRequest(
    @param:Schema(description = "적용 시작일(KST). 내일 이후만 가능", example = "2027-01-01")
    val effectiveFrom: LocalDate,

    @param:Schema(description = "단기 할증 월액(정류장당, 원 단위). 0이면 할증 없음", example = "12345")
    val shortTermSurchargeMonthly: BigDecimal,

    @param:Schema(description = "단기 할증을 붙이는 최대 계약 개월 수(0~120). 0이면 할증 없음. 할증이 있으면 혜택 최소 개월보다 작아야 한다", example = "5")
    val shortTermMaxMonths: Int,

    @param:Schema(description = "혜택(할인·보너스 개월·무료 시안 변경)을 주는 최소 계약 개월 수(1~120)", example = "12")
    val benefitMinMonths: Int,

    @param:Schema(description = "혜택을 주는 최대 계약 개월 수(최소 이상, 120 이하)", example = "12")
    val benefitMaxMonths: Int,

    @param:Schema(description = "혜택 계약의 연간 무료 시안 변경 횟수(0~100)", example = "3")
    val freeDesignChangesPerYear: Int,

    @param:Schema(description = "해지 희망일 전 통보 일수(0~365)", example = "17")
    val terminationNoticeDays: Int,

    @param:Schema(description = "해지월 이후 청구하는 개월 수(0~12)", example = "2")
    val billingMonthsAfterTermination: Int,

    @param:Schema(description = "납부 방식(MONTHLY, LUMP_SUM)마다 하나씩")
    val plans: List<ContractPricingPlanTermsRequest>,
) {

    init {
        val elements: Collection<ContractPricingPlanTermsRequest?> = plans
        if (elements.any { it == null }) throw BusinessException(CommonResult.VALIDATION_FAIL)
    }

    /** 포트 요청으로 옮긴다. */
    fun toPortRequest() = CreatePricingPolicyRequest(
        effectiveFrom = effectiveFrom,
        shortTermSurchargeMonthly = shortTermSurchargeMonthly,
        shortTermMaxMonths = shortTermMaxMonths,
        benefitMinMonths = benefitMinMonths,
        benefitMaxMonths = benefitMaxMonths,
        freeDesignChangesPerYear = freeDesignChangesPerYear,
        terminationNoticeDays = terminationNoticeDays,
        billingMonthsAfterTermination = billingMonthsAfterTermination,
        plans = plans.map { plan ->
            PricingPlanTerms(
                paymentPlan = plan.paymentPlan,
                bonusMonths = plan.bonusMonths,
                discountTiers = plan.discountTiers.map { PricingDiscountTier(it.minPaidStops, it.discountRate) },
            )
        },
    )
}

/** 납부 방식 하나의 보너스 개월과 할인 구간 */
@Schema(description = "납부 방식별 판매 조건")
data class ContractPricingPlanTermsRequest(
    @param:Schema(description = "납부 방식", example = "MONTHLY", allowableValues = ["MONTHLY", "LUMP_SUM"])
    val paymentPlan: String,

    @param:Schema(description = "혜택 계약에 청구 없이 더하는 노출 개월 수(0~12)", example = "3")
    val bonusMonths: Int,

    @param:Schema(description = "할인 구간(1~20개). 최소 유상 정류장 수 1부터 오름차순")
    val discountTiers: List<ContractPricingDiscountTierRequest>,
) {

    init {
        val elements: Collection<ContractPricingDiscountTierRequest?> = discountTiers
        if (elements.any { it == null }) throw BusinessException(CommonResult.VALIDATION_FAIL)
    }
}

/** 유상 정류장이 `minPaidStops`개 이상일 때의 할인율 */
@Schema(description = "할인 구간")
data class ContractPricingDiscountTierRequest(
    @param:Schema(description = "구간이 시작되는 유상 정류장 수", example = "3")
    val minPaidStops: Int,

    @param:Schema(description = "할인율(%, 0~100, 소수 2자리)", example = "3")
    val discountRate: BigDecimal,
)
