package com.media.bus.iam.sales.repository

import org.jetbrains.exposed.v1.core.Column
import org.jetbrains.exposed.v1.core.Op
import org.jetbrains.exposed.v1.core.max
import org.jetbrains.exposed.v1.jdbc.select

/** 조건에 맞는 판의 다음 등록 순번(최대값 + 1, 판이 없으면 1). 판 등록을 직렬화하는 잠금을 잡은 뒤 부른다 */
internal fun nextRevisionOf(revision: Column<Int>, condition: Op<Boolean>): Int {
    val max = revision.max()

    return (revision.table.select(max).where { condition }.firstOrNull()?.get(max) ?: 0) + 1
}
