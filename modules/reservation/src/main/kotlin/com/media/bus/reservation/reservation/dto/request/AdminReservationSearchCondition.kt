package com.media.bus.reservation.reservation.dto.request

import com.media.bus.reservation.reservation.entity.enums.ReservationStatus
import java.time.OffsetDateTime
import java.util.*

/** 관리자 회원 예약 검색 조건. null이면 거르지 않는다. 생성 일시는 양 끝을 포함한다 */
data class AdminReservationSearchCondition(
    val status: ReservationStatus? = null,
    val assigneeId: UUID? = null,
    val stopId: UUID? = null,
    val createdFrom: OffsetDateTime? = null,
    val createdTo: OffsetDateTime? = null,
)
