package com.media.bus.iam.sales.entity.enums

import com.media.bus.common.entity.common.BaseEnum

/** 직원 판매자 유형. 요율표도 이 유형별로 둔다 */
enum class SellerType(
    override val displayName: String,
) : BaseEnum {
    SALARIED("급여형"),
    INCENTIVE("인센티브형"),
    ;

    companion object {

        fun fromName(name: String): SellerType? = BaseEnum.fromName<SellerType>(name)
    }
}
