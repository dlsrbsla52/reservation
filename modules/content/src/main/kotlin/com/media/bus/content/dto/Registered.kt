package com.media.bus.content.dto

/** 등록 결과. 같은 이관 식별자가 있어 기존 항목을 돌려주면 [created]가 false다 */
data class Registered<T>(
    val item: T,
    val created: Boolean,
)
