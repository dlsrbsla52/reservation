package com.media.bus.content.service

import com.media.bus.common.exceptions.BusinessException
import com.media.bus.content.result.ContentResult

internal object ContentPaging {

    /** 페이지 번호와 크기가 허용 범위인지 확인한다. */
    fun requireValidPage(page: Int, size: Int) {
        if (page < 0 || size !in 1..100) throw BusinessException(ContentResult.INVALID_PAGE_REQUEST)
    }

    /** 검색어 길이를 확인하고 앞뒤 공백을 뗀다. 빈 검색어는 null이다. */
    fun normalizeKeyword(keyword: String?): String? {
        if ((keyword?.length ?: 0) > 100) throw BusinessException(ContentResult.INVALID_PAGE_REQUEST)

        return keyword?.trim()?.takeIf { it.isNotEmpty() }
    }

    /** 요청 ID 목록이 현재 항목 ID 집합과 정확히 같은지 확인한다. */
    fun <T> requireSameIds(requested: List<T>, current: Collection<T>) {
        if (requested.size != current.size || requested.toSet() != current.toSet()) {
            throw BusinessException(ContentResult.INVALID_SORT_ORDER)
        }
    }
}
