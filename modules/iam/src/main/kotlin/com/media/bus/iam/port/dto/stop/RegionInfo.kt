package com.media.bus.iam.port.dto.stop

/** 시도·시군구 지역 (`RegionLookupPort` 응답). level은 SIDO | SIGUNGU 이름 문자열이고 parentCode는 시군구의 상위 시도 코드다 */
data class RegionInfo(
    val code: String,
    val name: String,
    val level: String,
    val parentCode: String?,
    val active: Boolean,
) {

    companion object {

        const val SIDO = "SIDO"
        const val SIGUNGU = "SIGUNGU"
    }
}
