package com.media.bus.reservation.contract.pricing

import com.media.bus.common.entity.common.BaseEnum

/** 오늘(KST) 기준 판매 조건 판의 상태. 적용 예정 판만 지울 수 있다 */
enum class PricingPolicyState(
    override val displayName: String,
) : BaseEnum {
    SCHEDULED("적용 예정"),
    CURRENT("현재 적용"),
    SUPERSEDED("지난 판"),
    ;

    companion object {

        fun fromName(name: String): PricingPolicyState? = BaseEnum.fromName<PricingPolicyState>(name)
    }
}
