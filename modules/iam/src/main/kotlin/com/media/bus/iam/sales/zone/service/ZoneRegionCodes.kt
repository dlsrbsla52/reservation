package com.media.bus.iam.sales.zone.service

/** 지역 코드의 포함 관계. 시도 2자리가 시군구 5자리를 품고, 끝자리가 0인 시 코드가 앞 4자리가 같은 구 코드를 품는다 */
internal object ZoneRegionCodes {

    /** 두 지역이 같거나 한쪽이 다른 쪽을 품으면 참이다 */
    fun overlaps(first: String, second: String): Boolean = covers(first, second) || covers(second, first)

    private fun covers(outer: String, inner: String): Boolean =
        outer == inner ||
            (outer.length == SIDO_LENGTH && inner.startsWith(outer)) ||
            (outer.length == SIGUNGU_LENGTH && outer.endsWith('0') && inner.length == SIGUNGU_LENGTH && inner.startsWith(outer.dropLast(1)))

    private const val SIDO_LENGTH = 2
    private const val SIGUNGU_LENGTH = 5
}
