package com.media.bus.reservation.booking.entity

import com.media.bus.common.entity.common.BaseTable
import com.media.bus.reservation.booking.entity.enums.BookingAction
import com.media.bus.reservation.booking.entity.enums.BookingActorType
import com.media.bus.reservation.reservation.entity.ReservationTable
import com.media.bus.reservation.reservation.entity.enums.ReservationStatus
import org.jetbrains.exposed.v1.core.java.javaUUID
import org.jetbrains.exposed.v1.javatime.timestampWithTimeZone
import java.time.OffsetDateTime
import java.time.ZoneId

/** 파트너 부킹 이력 테이블. 쌓기만 하고 고치거나 지우지 않는다 */
object ReservationHistoryTable : BaseTable("reservation.reservation_history") {

    val reservationId = reference("reservation_id", ReservationTable)
    val action = enumerationByName<BookingAction>("action", 30)
    val fromStatus = enumerationByName<ReservationStatus>("from_status", 18).nullable()
    val toStatus = enumerationByName<ReservationStatus>("to_status", 18)
    val actorType = enumerationByName<BookingActorType>("actor_type", 20)
    val actorId = javaUUID("actor_id").nullable()
    val reason = varchar("reason", 500).nullable()
    val holdExpiresAt = timestampWithTimeZone("hold_expires_at").nullable()
    val createdAt = timestampWithTimeZone("created_at")
        .also { it.defaultValueFun = { OffsetDateTime.now(ZoneId.of("Asia/Seoul")) } }
}
