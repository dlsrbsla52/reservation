package com.media.bus.iam.sales.zone.entity.enums

import com.media.bus.common.entity.common.BaseEnum

/** 정류장이 회사의 판매 구역인지 판정한 결과 */
enum class ZoneJudgement(
    override val displayName: String,
) : BaseEnum {
    ALLOWED("허용"),
    OTHER_ZONE("다른 구역"),
    NO_ZONE("구역 없음"),
    UNKNOWN_REGION("지역 확인 전"),
    ;

    companion object {

        fun fromName(name: String): ZoneJudgement? = BaseEnum.fromName<ZoneJudgement>(name)
    }
}
