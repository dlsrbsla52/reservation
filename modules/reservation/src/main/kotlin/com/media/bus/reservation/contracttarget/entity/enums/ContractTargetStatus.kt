package com.media.bus.reservation.contracttarget.entity.enums

import com.media.bus.common.entity.common.BaseEnum

/** 계약 대상 상태. 지우지 않고 사용 중지한다 */
enum class ContractTargetStatus(
    override val displayName: String,
) : BaseEnum {
    ACTIVE("사용"),
    INACTIVE("사용 중지"),
    ;

    companion object {

        fun fromName(name: String): ContractTargetStatus? = BaseEnum.fromName<ContractTargetStatus>(name)
    }
}
