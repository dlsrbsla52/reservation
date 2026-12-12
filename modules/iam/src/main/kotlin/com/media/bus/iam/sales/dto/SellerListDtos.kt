package com.media.bus.iam.sales.dto

import com.media.bus.common.entity.common.BaseEnum
import com.media.bus.contract.entity.member.MemberType
import com.media.bus.iam.member.entity.enumerated.MemberStatus
import com.media.bus.iam.sales.entity.enums.SellerType
import io.swagger.v3.oas.annotations.media.Schema
import java.time.LocalDate
import java.time.OffsetDateTime
import java.util.*

/** 판매자 목록의 기준일 유형 조건. NONE은 기준일에 판매자 유형 기간이 없는 회원이다 */
enum class SellerTypeFilter(
    override val displayName: String,
    val sellerType: SellerType?,
) : BaseEnum {
    SALARIED("급여형", SellerType.SALARIED),
    INCENTIVE("인센티브형", SellerType.INCENTIVE),
    NONE("유형 없음", null),
    ;

    companion object {

        fun fromName(name: String): SellerTypeFilter? = BaseEnum.fromName<SellerTypeFilter>(name)
    }
}

/** 판매자 목록 조회 조건. date는 기준일이다 */
data class SellerSearchCondition(
    val date: LocalDate,
    val sellerType: SellerTypeFilter?,
    val keyword: String?,
    val page: Int,
    val size: Int,
)

/** 판매자 목록 행. 회원 칸은 관리자 회원 목록과 같고, 기준일 유형 칸은 그날 기간이 없으면 null이다 */
@Schema(description = "판매자 목록 행")
data class SellerListResponse(
    @param:Schema(description = "회원 ID")
    val memberId: UUID,
    @param:Schema(description = "로그인 아이디")
    val loginId: String,
    @param:Schema(description = "이메일")
    val email: String,
    @param:Schema(description = "회원 이름")
    val memberName: String,
    @param:Schema(description = "회원 유형")
    val memberType: MemberType,
    @param:Schema(description = "계정 상태")
    val status: MemberStatus,
    @param:Schema(description = "생성일시")
    val createdAt: OffsetDateTime,
    @param:Schema(description = "기준일에 적용되는 판매자 유형 기간 ID. 없으면 null")
    val periodId: UUID?,
    @param:Schema(description = "기준일의 판매자 유형 (SALARIED | INCENTIVE). 없으면 null")
    val sellerType: SellerType?,
    @param:Schema(description = "기준일 기간의 시작일. 없으면 null")
    val effectiveFrom: LocalDate?,
    @param:Schema(description = "기준일 기간의 종료일(포함). 끝나지 않았거나 기간이 없으면 null")
    val effectiveTo: LocalDate?,
    @param:Schema(description = "기준일 뒤에 시작하는 가장 가까운 기간. 없으면 null")
    val nextPeriod: SellerTypePeriodResponse?,
    @param:Schema(description = "지금 취소할 수 있는 기간 ID(마지막 기간이고 시작일이 이번 달 1일 이후). 없으면 null")
    val cancellablePeriodId: UUID?,
)
