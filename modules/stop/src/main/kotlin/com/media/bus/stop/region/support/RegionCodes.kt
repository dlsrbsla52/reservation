package com.media.bus.stop.region.support

/** 지역 코드 형식. 시도는 법정동코드 앞 2자리, 시군구는 앞 5자리다. changelog 속성 stop.sidoCodePattern·stop.sigunguCodePattern의 원본이다 */
object RegionCodes {

    const val SIDO_CODE_PATTERN = "[0-9]{2}"
    const val SIGUNGU_CODE_PATTERN = "[0-9]{5}"

    private val SIDO = Regex(SIDO_CODE_PATTERN)
    private val SIGUNGU = Regex(SIGUNGU_CODE_PATTERN)

    /** 시도 코드 형식인지 */
    fun isSido(code: String): Boolean = SIDO.matches(code)

    /** 시군구 코드 형식인지 */
    fun isSigungu(code: String): Boolean = SIGUNGU.matches(code)
}
