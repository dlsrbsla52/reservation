package com.media.bus.reservation.booking.entity

import org.jetbrains.exposed.v1.core.Column
import org.jetbrains.exposed.v1.core.dao.id.EntityID
import org.jetbrains.exposed.v1.core.dao.id.IdTable
import org.jetbrains.exposed.v1.core.java.javaUUID
import org.jetbrains.exposed.v1.javatime.timestampWithTimeZone
import java.time.OffsetDateTime
import java.time.ZoneId

/** 파트너 부킹 설정. 한 줄만 둔다(id는 [SINGLE_ID]). 한 줄 CHECK와 일수 범위 CHECK는 changelog에 둔다 */
object PartnerBookingSettingTable : IdTable<Short>("reservation.partner_booking_setting") {

    const val SINGLE_ID: Short = 1

    override val id: Column<EntityID<Short>> = short("id").entityId()
    val defaultHoldDays = integer("default_hold_days").nullable()
    val updatedBy = javaUUID("updated_by").nullable()
    val updatedAt = timestampWithTimeZone("updated_at")
        .also { it.defaultValueFun = { OffsetDateTime.now(ZoneId.of("Asia/Seoul")) } }

    override val primaryKey = PrimaryKey(id)
}
