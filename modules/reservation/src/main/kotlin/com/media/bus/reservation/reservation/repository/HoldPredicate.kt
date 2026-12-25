package com.media.bus.reservation.reservation.repository

import com.media.bus.reservation.reservation.entity.ReservationTable
import com.media.bus.reservation.reservation.entity.enums.ReservationStatus
import org.jetbrains.exposed.v1.core.*
import java.time.OffsetDateTime

/** 지금 광고면을 잡고 있는 예약·부킹. 진행 중이고 만료 시각이 지나지 않았으며, 만료 일시가 없으면 만료되지 않은 것이다 */
internal fun isActiveHold(now: OffsetDateTime): Op<Boolean> =
    (ReservationTable.status inList ReservationStatus.HOLDING) and
        (ReservationTable.holdExpiresAt.isNull() or (ReservationTable.holdExpiresAt greaterEq now))
