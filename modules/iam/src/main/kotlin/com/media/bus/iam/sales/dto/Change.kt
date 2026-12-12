package com.media.bus.iam.sales.dto

/** 서비스가 Facade에 돌려주는 변경 전후 값. before는 바뀌기 전 값이거나 새 판이 대신한 이전 판이고, 없으면 null이다 */
data class Change<out T : Any>(
    val before: T?,
    val after: T,
)
