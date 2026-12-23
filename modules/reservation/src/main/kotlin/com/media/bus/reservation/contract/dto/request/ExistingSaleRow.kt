package com.media.bus.reservation.contract.dto.request

import java.time.LocalDate
import java.util.*

/** 정류장이 정해진 기존 판매분 한 줄 */
data class ExistingSaleRow(
    val stopId: UUID,
    val stopName: String,
    val endDate: LocalDate,
)
