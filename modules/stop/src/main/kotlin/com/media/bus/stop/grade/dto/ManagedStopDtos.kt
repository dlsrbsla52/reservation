package com.media.bus.stop.grade.dto

import com.media.bus.stop.grade.entity.enums.ManagedStopStatus
import com.media.bus.stop.grade.entity.enums.SalesGrade
import java.util.*

/** 관리 대상 정류장 목록의 한 줄 */
data class ManagedStopView(
    val stopId: UUID,
    val standardStopId: String,
    val arsNo: String?,
    val stopName: String,
    val grade: SalesGrade?,
    val status: ManagedStopStatus,
    val regionName: String?,
)

/** 부킹할 수 있는 정류장 */
data class BookableStopView(
    val stopId: UUID,
    val standardStopId: String,
    val arsNo: String?,
    val stopName: String,
)

/** 부킹 목록과 상세에 붙일 정류장 값. 관리 대상이 아니면 등급과 지역 이름이 비어 있다 */
data class BookingStopView(
    val standardStopId: String,
    val xCrd: String,
    val yCrd: String,
    val grade: SalesGrade?,
    val regionName: String?,
)

/** 관리 대상 정류장의 현재 등급과 부킹 가능 여부 */
data class ManagedStopInfo(
    val grade: SalesGrade?,
    val bookable: Boolean,
)

/** 현재 등급표에서 코드로 찾은 줄. 아직 등록되지 않았으면 stopId가 비어 있다 */
data class GradeCandidate(
    val standardStopId: String,
    val arsNo: String,
    val stopName: String,
    val stopId: UUID?,
)
