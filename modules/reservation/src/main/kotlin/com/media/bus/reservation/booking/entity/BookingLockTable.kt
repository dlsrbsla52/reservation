package com.media.bus.reservation.booking.entity

import org.jetbrains.exposed.v1.core.Table
import org.jetbrains.exposed.v1.javatime.timestampWithTimeZone
import java.time.OffsetDateTime
import java.time.ZoneId

/** 잠금 전용 테이블. 행은 지우지 않는다 */
object BookingLockTable : Table("reservation.booking_lock") {

    val lockKey = varchar("lock_key", 80)
    val createdAt = timestampWithTimeZone("created_at")
        .also { it.defaultValueFun = { OffsetDateTime.now(ZoneId.of("Asia/Seoul")) } }

    override val primaryKey = PrimaryKey(lockKey, name = "pk_booking_lock")
}
