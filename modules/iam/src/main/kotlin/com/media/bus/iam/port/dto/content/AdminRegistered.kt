package com.media.bus.iam.port.dto.content

/** 콘텐츠 등록 결과. 같은 legacyIdx가 있어 기존 항목을 돌려주면 [created]가 false다 */
data class AdminRegistered<T>(
    val item: T,
    val created: Boolean,
)
