package com.media.bus.reservation.contract.pricing

import com.media.bus.common.entity.common.BaseEnum

/** 계약 납부 방식 */
enum class PaymentPlan(
    override val displayName: String,
) : BaseEnum {
    MONTHLY("월납"),
    LUMP_SUM("일시납"),
    ;

    companion object {

        fun fromName(name: String): PaymentPlan? = BaseEnum.fromName<PaymentPlan>(name)
    }
}
