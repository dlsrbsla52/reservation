package com.media.bus.reservation.contract.entity.enums

import com.media.bus.common.entity.common.BaseEnum

/** 계약이 만들어진 경로 */
enum class ContractOrigin(
    override val displayName: String,
) : BaseEnum {
    NORMAL("일반 계약"),
    EXISTING_SALE("기존 판매분"),
    ;

    companion object {

        fun fromName(name: String): ContractOrigin? = BaseEnum.fromName<ContractOrigin>(name)
    }
}
