package com.media.bus.reservation.booking.entity

import com.media.bus.common.entity.common.BaseTable
import org.jetbrains.exposed.v1.core.java.javaUUID
import org.jetbrains.exposed.v1.javatime.date
import org.jetbrains.exposed.v1.javatime.timestampWithTimeZone
import java.time.OffsetDateTime
import java.time.ZoneId

/** 한 번에 승인한 부킹 묶음. 행은 고치지 않고, 승인 정보를 고치면 새 행을 만든다. FK와 CHECK는 changelog에 둔다 */
object BookingApprovalGroupTable : BaseTable("reservation.booking_approval_group") {

    val agencyId = javaUUID("agency_id")
    val contractTargetId = javaUUID("contract_target_id")
    val contractStartDate = date("contract_start_date")
    val contractEndDate = date("contract_end_date")
    val approvedBy = javaUUID("approved_by")
    val reason = varchar("reason", 500).nullable()
    val previousGroupId = javaUUID("previous_group_id").nullable()
    val createdAt = timestampWithTimeZone("created_at")
        .also { it.defaultValueFun = { OffsetDateTime.now(ZoneId.of("Asia/Seoul")) } }
}
