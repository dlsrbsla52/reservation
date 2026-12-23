package com.media.bus.reservation.reservation.entity

import com.media.bus.common.entity.common.DateBaseTable
import com.media.bus.reservation.reservation.entity.enums.BookingChannel
import com.media.bus.reservation.reservation.entity.enums.ReservationStatus
import com.media.bus.reservation.slot.StopSlot
import org.jetbrains.exposed.v1.core.java.javaUUID
import org.jetbrains.exposed.v1.javatime.date
import org.jetbrains.exposed.v1.javatime.timestampWithTimeZone

/** 예약 테이블 정의 */
object ReservationTable : DateBaseTable("reservation.reservation") {

    val memberId = javaUUID("member_id")
    val stopId = javaUUID("stop_id")
    val slotNo = short("slot_no").default(StopSlot.DEFAULT_NO)
    val status = enumerationByName<ReservationStatus>("status", 18)
    val holdExpiresAt = timestampWithTimeZone("hold_expires_at").nullable()
    val consultationRequestedAt = timestampWithTimeZone("consultation_requested_at")
    val desiredContractStartDate = date("desired_contract_start_date")
    val assigneeId = javaUUID("assignee_id").nullable()
    val channel = enumerationByName<BookingChannel>("channel", 20).default(BookingChannel.MEMBER)
    val agencyId = javaUUID("agency_id").nullable()
    val bookingGroupId = javaUUID("booking_group_id").nullable()
    val advertiserName = varchar("advertiser_name", 100).nullable()
    val requestMemo = varchar("request_memo", 500).nullable()
    val stopName = varchar("stop_name", 50).nullable()
    val arsNo = varchar("ars_no", 50).nullable()
    val confirmGroupId = javaUUID("confirm_group_id").nullable()
    val contractMonths = integer("contract_months").nullable()
    val contactName = varchar("contact_name", 50).nullable()
    val contactPhone = varchar("contact_phone", 20).nullable()
    val contactEmail = varchar("contact_email", 100).nullable()
}
