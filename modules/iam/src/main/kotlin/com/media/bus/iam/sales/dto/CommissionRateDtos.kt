package com.media.bus.iam.sales.dto

import com.media.bus.iam.sales.entity.CommissionPremiumDistrictEntity
import com.media.bus.iam.sales.entity.CommissionPremiumDistrictVersionEntity
import com.media.bus.iam.sales.entity.CommissionRateTableEntity
import com.media.bus.iam.sales.entity.SalesAgencyRateEntity
import com.media.bus.iam.sales.entity.enums.SellerType
import io.swagger.v3.oas.annotations.media.Schema
import jakarta.validation.Valid
import jakarta.validation.constraints.*
import java.math.BigDecimal
import java.time.LocalDate
import java.time.OffsetDateTime
import java.util.*

private const val MAX_PREMIUM_DISTRICTS = 100
private const val PREMIUM_DISTRICTS_TOO_MANY = "할증 자치구는 ${MAX_PREMIUM_DISTRICTS}개 이하로 입력해주세요."

/** 요율표 판 한 장의 요율 칸. 단건 등록 요청과 묶음 등록 요청이 같은 검증을 받는다 */
interface CommissionRateTableFields {

    @get:NotNull(message = "기본 요율을 입력해주세요.")
    @get:DecimalMin(value = "0.00", message = "요율은 0% 이상이어야 합니다.")
    @get:DecimalMax(value = "100.00", message = "요율은 100% 이하이어야 합니다.")
    @get:Digits(integer = 3, fraction = 2, message = "요율은 소수점 둘째 자리까지 입력해주세요.")
    val baseRate: BigDecimal

    @get:NotNull(message = "할증 자치구 요율을 입력해주세요.")
    @get:DecimalMin(value = "0.00", message = "요율은 0% 이상이어야 합니다.")
    @get:DecimalMax(value = "100.00", message = "요율은 100% 이하이어야 합니다.")
    @get:Digits(integer = 3, fraction = 2, message = "요율은 소수점 둘째 자리까지 입력해주세요.")
    val premiumRate: BigDecimal

    @get:Min(value = 0, message = "하위 구간 개수는 0 이상이어야 합니다.")
    @get:Max(value = 1000, message = "하위 구간 개수는 1000 이하이어야 합니다.")
    val lowTierCount: Int?

    @get:DecimalMin(value = "0.00", message = "요율은 0% 이상이어야 합니다.")
    @get:DecimalMax(value = "100.00", message = "요율은 100% 이하이어야 합니다.")
    @get:Digits(integer = 3, fraction = 2, message = "요율은 소수점 둘째 자리까지 입력해주세요.")
    val lowTierRate: BigDecimal?

    val premiumCountsTowardTier: Boolean?
}

/** 수수료 요율표 판 등록 요청. 급여형은 하위 구간 칸 셋이 필수이고, 인센티브형은 셋 모두 비운다 */
data class CreateCommissionRateTableRequest(
    @param:Schema(description = "판매자 유형 (SALARIED | INCENTIVE)")
    @field:NotNull(message = "판매자 유형을 선택해주세요.")
    val sellerType: SellerType,
    @param:Schema(description = "적용 시작일(yyyy-MM-dd, 한국 날짜 이번 달 1일 이후, 포함)")
    @field:NotNull(message = "적용 시작일을 입력해주세요.")
    val effectiveFrom: LocalDate,
    @param:Schema(description = "기본 요율(%). 급여형은 하위 구간 밖 정류장 요율")
    override val baseRate: BigDecimal,
    @param:Schema(description = "할증 자치구 정류장 요율(%)")
    override val premiumRate: BigDecimal,
    @param:Schema(description = "급여형 하위 구간 개수(0~1000). 인센티브형은 생략")
    override val lowTierCount: Int?,
    @param:Schema(description = "급여형 하위 구간 요율(%). 인센티브형은 생략")
    override val lowTierRate: BigDecimal?,
    @param:Schema(description = "급여형에서 할증 자치구 정류장을 하위 구간 개수·순위에 넣는지. 인센티브형은 생략")
    override val premiumCountsTowardTier: Boolean?,
    @param:Schema(description = "등록 사유(500자 이하)")
    @field:Size(max = 500, message = "사유는 500자 이하로 입력해주세요.")
    val reason: String?,
) : CommissionRateTableFields

/** 묶음 등록의 요율표 한 장. 유형·시작일·사유는 묶음 요청이 정한다 */
data class CommissionRateTableValues(
    @param:Schema(description = "기본 요율(%). 급여형은 하위 구간 밖 정류장 요율")
    override val baseRate: BigDecimal,
    @param:Schema(description = "할증 자치구 정류장 요율(%)")
    override val premiumRate: BigDecimal,
    @param:Schema(description = "급여형 하위 구간 개수(0~1000). 인센티브형은 생략")
    override val lowTierCount: Int?,
    @param:Schema(description = "급여형 하위 구간 요율(%). 인센티브형은 생략")
    override val lowTierRate: BigDecimal?,
    @param:Schema(description = "급여형에서 할증 자치구 정류장을 하위 구간 개수·순위에 넣는지. 인센티브형은 생략")
    override val premiumCountsTowardTier: Boolean?,
) : CommissionRateTableFields

/** 같은 적용 시작일로 인센티브형 요율표·급여형 요율표·할증 자치구 목록 판 중 하나 이상을 함께 등록하는 요청 */
data class CreateCommissionPolicyVersionsRequest(
    @param:Schema(description = "적용 시작일(yyyy-MM-dd, 한국 날짜 이번 달 1일 이후, 포함). 묶음의 모든 판에 쓴다")
    @field:NotNull(message = "적용 시작일을 입력해주세요.")
    val effectiveFrom: LocalDate,
    @param:Schema(description = "등록 사유(500자 이하). 묶음의 모든 판에 쓴다")
    @field:Size(max = 500, message = "사유는 500자 이하로 입력해주세요.")
    val reason: String?,
    @param:Schema(description = "인센티브형 요율표. 하위 구간 칸 셋은 비운다. 생략하면 등록하지 않는다")
    @field:Valid
    val incentive: CommissionRateTableValues?,
    @param:Schema(description = "급여형 요율표. 하위 구간 칸 셋이 필수다. 생략하면 등록하지 않는다")
    @field:Valid
    val salaried: CommissionRateTableValues?,
    @param:Schema(description = "할증 자치구 목록 전체(최대 100개, 중복 불가). 빈 목록이면 그날부터 할증 자치구가 없다. 생략하면 등록하지 않는다")
    @field:Size(max = MAX_PREMIUM_DISTRICTS, message = PREMIUM_DISTRICTS_TOO_MANY)
    @field:Valid
    val premiumDistricts: List<PremiumDistrictItem>?,
)

/** 묶음 등록 결과. 판마다 새 판과 그 시작일에 그때까지 적용되던 판이고, 보내지 않은 판은 null이다 */
data class CommissionPolicyVersionsChange(
    val effectiveFrom: LocalDate,
    val incentive: Change<CommissionRateTableResponse>?,
    val salaried: Change<CommissionRateTableResponse>?,
    val premiumDistricts: Change<PremiumDistrictVersionResponse>?,
)

/** 묶음 등록 응답. 보내지 않은 판은 null이다 */
data class CommissionPolicyVersionsResponse(
    val effectiveFrom: LocalDate,
    val incentive: CommissionRateTableResponse?,
    val salaried: CommissionRateTableResponse?,
    val premiumDistricts: PremiumDistrictVersionResponse?,
)

/** 수수료 요율표 판 응답. revision은 같은 시작일 안의 등록 순번이고 큰 판이 쓰인다 */
data class CommissionRateTableResponse(
    val id: UUID,
    val sellerType: SellerType,
    val effectiveFrom: LocalDate,
    val revision: Int,
    val baseRate: BigDecimal,
    val premiumRate: BigDecimal,
    val lowTierCount: Int?,
    val lowTierRate: BigDecimal?,
    val premiumCountsTowardTier: Boolean?,
    val reason: String?,
    val createdBy: UUID,
    val createdAt: OffsetDateTime,
) {

    companion object {

        fun from(entity: CommissionRateTableEntity) = CommissionRateTableResponse(
            id = entity.id.value,
            sellerType = entity.sellerType,
            effectiveFrom = entity.effectiveFrom,
            revision = entity.revision,
            baseRate = entity.baseRate,
            premiumRate = entity.premiumRate,
            lowTierCount = entity.lowTierCount,
            lowTierRate = entity.lowTierRate,
            premiumCountsTowardTier = entity.premiumCountsTowardTier,
            reason = entity.reason,
            createdBy = entity.createdBy,
            createdAt = entity.createdAt,
        )
    }
}

/** 기준일에 적용되는 요율표와 할증 자치구 목록 응답. 판이 없으면 null */
data class EffectiveCommissionPolicyResponse(
    val date: LocalDate,
    val incentive: CommissionRateTableResponse?,
    val salaried: CommissionRateTableResponse?,
    val premiumDistricts: PremiumDistrictVersionResponse?,
)

/** 시도·자치구 한 칸. 키 형식은 정류장 등급표의 시도·자치구 값과 같다 */
data class PremiumDistrictItem(
    @param:Schema(description = "시/도 키(50자 이하)")
    @field:NotBlank(message = "시/도를 입력해주세요.")
    @field:Size(max = 50, message = "시/도는 50자 이하로 입력해주세요.")
    val sidoCode: String,
    @param:Schema(description = "자치구 키(50자 이하)")
    @field:NotBlank(message = "자치구를 입력해주세요.")
    @field:Size(max = 50, message = "자치구는 50자 이하로 입력해주세요.")
    val sigunguCode: String,
)

/** 할증 자치구 목록 판 등록 요청. 목록 전체를 보낸다. 빈 목록이면 그날부터 할증 자치구가 없다 */
data class CreatePremiumDistrictVersionRequest(
    @param:Schema(description = "적용 시작일(yyyy-MM-dd, 한국 날짜 이번 달 1일 이후, 포함)")
    @field:NotNull(message = "적용 시작일을 입력해주세요.")
    val effectiveFrom: LocalDate,
    @param:Schema(description = "할증 자치구 목록 전체(최대 100개, 중복 불가)")
    @field:NotNull(message = "할증 자치구 목록을 보내주세요.")
    @field:Size(max = MAX_PREMIUM_DISTRICTS, message = PREMIUM_DISTRICTS_TOO_MANY)
    @field:Valid
    val districts: List<PremiumDistrictItem>,
    @param:Schema(description = "등록 사유(500자 이하)")
    @field:Size(max = 500, message = "사유는 500자 이하로 입력해주세요.")
    val reason: String?,
)

/** 할증 자치구 목록 판 응답 */
data class PremiumDistrictVersionResponse(
    val id: UUID,
    val effectiveFrom: LocalDate,
    val revision: Int,
    val districts: List<PremiumDistrictItem>,
    val reason: String?,
    val createdBy: UUID,
    val createdAt: OffsetDateTime,
) {

    companion object {

        fun from(version: CommissionPremiumDistrictVersionEntity, districts: List<CommissionPremiumDistrictEntity>) =
            of(version, districts.map { PremiumDistrictItem(it.sidoCode, it.sigunguCode) })

        fun of(version: CommissionPremiumDistrictVersionEntity, districts: List<PremiumDistrictItem>) =
            PremiumDistrictVersionResponse(
                id = version.id.value,
                effectiveFrom = version.effectiveFrom,
                revision = version.revision,
                districts = districts.sortedWith(compareBy(PremiumDistrictItem::sidoCode, PremiumDistrictItem::sigunguCode)),
                reason = version.reason,
                createdBy = version.createdBy,
                createdAt = version.createdAt,
            )
    }
}

/** 대행사 고정 요율 판 등록 요청 */
data class CreateSalesAgencyRateRequest(
    @param:Schema(description = "고정 수수료율(%)")
    @field:NotNull(message = "요율을 입력해주세요.")
    @field:DecimalMin(value = "0.00", message = "요율은 0% 이상이어야 합니다.")
    @field:DecimalMax(value = "100.00", message = "요율은 100% 이하이어야 합니다.")
    @field:Digits(integer = 3, fraction = 2, message = "요율은 소수점 둘째 자리까지 입력해주세요.")
    val rate: BigDecimal,
    @param:Schema(description = "적용 시작일(yyyy-MM-dd, 한국 날짜 이번 달 1일 이후, 포함)")
    @field:NotNull(message = "적용 시작일을 입력해주세요.")
    val effectiveFrom: LocalDate,
    @param:Schema(description = "등록 사유(500자 이하)")
    @field:Size(max = 500, message = "사유는 500자 이하로 입력해주세요.")
    val reason: String?,
)

/** 대행사 고정 요율 판 응답 */
data class SalesAgencyRateResponse(
    val id: UUID,
    val agencyId: UUID,
    val rate: BigDecimal,
    val effectiveFrom: LocalDate,
    val revision: Int,
    val reason: String?,
    val createdBy: UUID,
    val createdAt: OffsetDateTime,
) {

    companion object {

        fun from(entity: SalesAgencyRateEntity) = SalesAgencyRateResponse(
            id = entity.id.value,
            agencyId = entity.agencyId.value,
            rate = entity.rate,
            effectiveFrom = entity.effectiveFrom,
            revision = entity.revision,
            reason = entity.reason,
            createdBy = entity.createdBy,
            createdAt = entity.createdAt,
        )
    }
}
