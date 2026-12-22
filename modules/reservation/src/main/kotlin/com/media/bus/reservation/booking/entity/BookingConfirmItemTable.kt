package com.media.bus.reservation.booking.entity

import com.media.bus.reservation.booking.entity.enums.UnitPriceSource
import org.jetbrains.exposed.v1.core.dao.id.CompositeIdTable
import org.jetbrains.exposed.v1.core.java.javaUUID
import org.jetbrains.exposed.v1.javatime.timestampWithTimeZone
import java.time.OffsetDateTime
import java.time.ZoneId

/** 확정 그룹의 부킹마다 한 줄. 정류장·등급·단가·지역은 확정한 때의 값이고 글자 칸 넷은 나중에 채운다. FK와 CHECK는 changelog에 둔다 */
object BookingConfirmItemTable : CompositeIdTable("reservation.booking_confirm_item") {

    val groupId = javaUUID("group_id").entityId()
    val reservationId = javaUUID("reservation_id").entityId()
    val standardStopId = varchar("standard_stop_id", 50)
    val arsNo = varchar("ars_no", 50).nullable()
    val stopName = varchar("stop_name", 50)
    val grade = varchar("grade", 20)
    val unitPrice = decimal("unit_price", 15, 2)
    val unitPriceSource = enumerationByName<UnitPriceSource>("unit_price_source", 20)
    val regionName = varchar("region_name", 100).nullable()
    val creativeNote = varchar("creative_note", 500).nullable()
    val reportNote = varchar("report_note", 500).nullable()
    val replacementNote = varchar("replacement_note", 500).nullable()
    val note = varchar("note", 500).nullable()
    val updatedBy = javaUUID("updated_by")
    val updatedAt = timestampWithTimeZone("updated_at")
        .also { it.defaultValueFun = { OffsetDateTime.now(ZoneId.of("Asia/Seoul")) } }

    override val primaryKey = PrimaryKey(groupId, reservationId)
}
