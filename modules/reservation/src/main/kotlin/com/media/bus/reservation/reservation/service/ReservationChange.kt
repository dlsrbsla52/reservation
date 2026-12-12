package com.media.bus.reservation.reservation.service

import com.media.bus.reservation.reservation.hold.SlotRef
import com.media.bus.reservation.support.ValueChange

/** 예약 상태 변경 결과. [released]는 선점이 풀린 광고면이고, 계속 선점 중이면 null이다. */
data class ReservationChange(
    val values: ValueChange,
    val released: SlotRef?,
)
