package com.media.bus.reservation.booking.entity

import com.media.bus.common.entity.common.BaseTable
import com.media.bus.reservation.contract.pricing.PaymentPlan
import org.jetbrains.exposed.v1.core.java.javaUUID
import org.jetbrains.exposed.v1.javatime.date
import org.jetbrains.exposed.v1.javatime.timestampWithTimeZone
import java.time.OffsetDateTime
import java.time.ZoneId

/** 한 번에 확정한 부킹 묶음. 행은 고치지 않고, 확정 정보를 고치면 새 행을 만든다. FK와 CHECK는 changelog에 둔다 */
object BookingConfirmGroupTable : BaseTable("reservation.booking_confirm_group") {

    val agencyId = javaUUID("agency_id")
    val contractTargetId = javaUUID("contract_target_id")
    val bookingDate = date("booking_date")
    val contractStartDate = date("contract_start_date")
    val contractEndDate = date("contract_end_date")
    val paymentType = enumerationByName<PaymentPlan>("payment_type", 20)
    val confirmedBy = javaUUID("confirmed_by")
    val previousGroupId = javaUUID("previous_group_id").nullable()
    val createdAt = timestampWithTimeZone("created_at")
        .also { it.defaultValueFun = { OffsetDateTime.now(ZoneId.of("Asia/Seoul")) } }
}
