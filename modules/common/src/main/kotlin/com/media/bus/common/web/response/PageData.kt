package com.media.bus.common.web.response

/** 페이지 메타 정보 */
data class PageData(
    val totalCnt: Long,
    val pageRows: Int,
    val pageNum: Int,
)
