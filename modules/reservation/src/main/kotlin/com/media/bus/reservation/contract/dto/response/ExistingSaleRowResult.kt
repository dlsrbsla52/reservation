package com.media.bus.reservation.contract.dto.response

import com.media.bus.reservation.contract.entity.enums.ExistingSaleOutcome
import java.util.*

/** 기존 판매분 한 줄의 결과. contractId는 넣었을 때만 있다 */
data class ExistingSaleRowResult(
    val stopId: UUID,
    val outcome: ExistingSaleOutcome,
    val contractId: UUID?,
    val hasActiveBooking: Boolean,
)
