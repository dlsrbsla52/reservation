package com.media.bus.iam.sales.entity.enums

import com.media.bus.common.entity.common.BaseEnum

/** 대행사 거래 상태 */
enum class SalesAgencyStatus(
    override val displayName: String,
) : BaseEnum {
    ACTIVE("거래 중"),
    INACTIVE("거래 중지"),
    ;

    companion object {

        fun fromName(name: String): SalesAgencyStatus? = BaseEnum.fromName<SalesAgencyStatus>(name)
    }
}
