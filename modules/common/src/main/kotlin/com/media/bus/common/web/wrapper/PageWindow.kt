package com.media.bus.common.web.wrapper

/**
 * ## 목록 조회의 페이지 범위
 *
 * [page]는 0부터 센다. 요청에서 받은 값은 [of]로 만들어 범위를 벗어난 값을 보정한다.
 * 범위를 벗어난 요청을 거절(400)해야 하는 API에는 쓰지 않는다.
 */
data class PageWindow(
    val page: Int,
    val size: Int,
) {

    /** 건너뛸 행 수. 페이지 번호가 커도 넘치지 않게 `Long`으로 계산한다. */
    val offset: Long
        get() = page.toLong() * size

    companion object {

        /** 한 페이지에 담을 수 있는 최대 행 수. */
        const val MAX_SIZE = 100

        /** 페이지 번호는 0 이상, 크기는 1 이상 [MAX_SIZE] 이하로 보정한다. */
        fun of(page: Int, size: Int): PageWindow = PageWindow(page.coerceAtLeast(0), size.coerceIn(1, MAX_SIZE))
    }
}
