package com.media.bus.stop.grade.entity.enums

import com.media.bus.common.entity.common.BaseEnum

/** 정류장 지역을 정한 방법 */
enum class RegionSource(
    override val displayName: String,
) : BaseEnum {
    KAKAO("카카오 판정"),
    MANUAL("직접 입력"),
    ;

    companion object {

        fun fromName(name: String): RegionSource? = BaseEnum.fromName<RegionSource>(name)
    }
}
