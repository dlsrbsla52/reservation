package com.media.bus.iam.port.dto.reservation

import java.time.LocalDate
import java.util.*

/** 정류장이 정해진 기존 판매분 한 줄 (`ExistingSaleAdminPort` 입력) */
data class ExistingSaleSlotRow(
    val stopId: UUID,
    val stopName: String,
    val endDate: LocalDate,
)

/** 기존 판매분 한 줄의 결과 (`ExistingSaleAdminPort` 응답). outcome은 READY | CREATED | ALREADY_SOLD | ENDED | FAILED다 */
data class ExistingSaleSlotResult(
    val stopId: UUID,
    val outcome: String,
    val contractId: UUID?,
    val hasActiveBooking: Boolean,
)
