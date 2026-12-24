package com.media.bus.stop.repository

import com.media.bus.common.persistence.containsPattern
import com.media.bus.stop.entity.StopTable
import org.jetbrains.exposed.v1.core.Op
import org.jetbrains.exposed.v1.core.like
import org.jetbrains.exposed.v1.core.or

internal const val LOOKUP_CHUNK = 1_000

/** 정류소 이름, 표준 ID, 정류장 번호 가운데 하나에 검색어가 들어 있는 조건 */
internal fun stopKeywordPredicate(keyword: String): Op<Boolean> {
    val pattern = containsPattern(keyword)

    return (StopTable.stopName like pattern) or (StopTable.stopId like pattern) or (StopTable.arsNo like pattern)
}
