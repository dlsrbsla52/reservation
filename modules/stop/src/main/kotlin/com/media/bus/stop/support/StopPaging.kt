package com.media.bus.stop.support

import com.media.bus.common.exceptions.BusinessException
import com.media.bus.stop.result.StopResult

/** 정류소 목록들이 같이 쓰는 페이지와 검색어 규칙 */
object StopPaging {

    private const val MAX_PAGE_SIZE = 100
    private const val MAX_KEYWORD_LENGTH = 200

    /** 범위를 벗어난 요청은 보정하지 않고 400(S0005)으로 거절한다 */
    fun requireValid(
        keyword: String?,
        page: Int,
        size: Int,
    ) {
        if (page < 0 || size !in 1..MAX_PAGE_SIZE || (keyword?.length ?: 0) > MAX_KEYWORD_LENGTH) {
            throw BusinessException(StopResult.INVALID_PAGE_REQUEST)
        }
    }

    /** 앞뒤 공백을 빼고, 비었으면 null이다 */
    fun normalizeKeyword(keyword: String?): String? = keyword?.trim()?.takeIf { it.isNotEmpty() }
}
