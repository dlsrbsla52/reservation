package com.media.bus.reservation.contract.entity.enums

import com.media.bus.common.entity.common.BaseEnum

/** 기존 판매분 한 줄을 계약으로 넣은 결과 */
enum class ExistingSaleOutcome(
    override val displayName: String,
) : BaseEnum {
    READY("넣을 수 있음"),
    CREATED("넣음"),
    ALREADY_SOLD("겹치는 계약이 있음"),
    ENDED("종료일이 지남"),
    FAILED("넣지 못함"),
    ;

    companion object {

        fun fromName(name: String): ExistingSaleOutcome? = BaseEnum.fromName<ExistingSaleOutcome>(name)
    }
}
