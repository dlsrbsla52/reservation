package com.media.bus.common.web.wrapper

import java.io.Serializable

/**
 * ## Paging Result 객체
 *
 * ArrayList 상속 대신 컴포지션으로 items 리스트를 보유한다.
 * items는 읽기 전용 `List`이고, 페이징 메타(totalCnt, pageRows, pageNum)도 변경 불가하다.
 */
data class PageResult<E>(
    val items: List<E>,
    val totalCnt: Long,
    val pageRows: Int,
    val pageNum: Int,
) : Serializable {

    /** 페이징 메타(totalCnt, pageRows, pageNum)는 그대로 두고 items만 변환한 새 페이지를 만든다. */
    fun <R> map(transform: (E) -> R): PageResult<R> =
        PageResult(items = items.map(transform), totalCnt = totalCnt, pageRows = pageRows, pageNum = pageNum)

    companion object {

        private const val serialVersionUID: Long = -4202447654651104371L
    }
}
