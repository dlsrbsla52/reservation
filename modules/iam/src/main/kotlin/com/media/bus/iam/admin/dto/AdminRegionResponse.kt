package com.media.bus.iam.admin.dto

import com.media.bus.iam.port.dto.stop.RegionInfo
import io.swagger.v3.oas.annotations.media.Schema

/** 관리자 지역 선택용 시도·시군구 응답 */
@Schema(description = "시도·시군구 지역")
data class AdminRegionResponse(
    @param:Schema(description = "법정동코드 앞 2자리(시도) 또는 5자리(시군구)")
    val code: String,
    @param:Schema(description = "이름. 시도는 전체 이름, 시군구는 시도 이름을 뺀 이름")
    val name: String,
    @param:Schema(description = "단계 (SIDO | SIGUNGU)")
    val level: String,
    @param:Schema(description = "상위 시도 코드. 시도는 null")
    val parentCode: String?,
) {

    companion object {

        fun of(region: RegionInfo) = AdminRegionResponse(
            code = region.code,
            name = region.name,
            level = region.level,
            parentCode = region.parentCode,
        )
    }
}
