package com.media.bus.settlement.rate

import com.media.bus.common.entity.common.BaseEnum

/** 직원 판매자의 수수료 유형 */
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
