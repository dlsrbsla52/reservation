package com.media.bus.iam.port.dto.stop

import java.math.BigDecimal
import java.util.*

/** 확정에 복사할 정류장 값 (`BookingStopLookupPort` 응답). grade는 지금 등급, unitPriceSource는 STOP | GRADE이고 단가가 없으면 둘 다 null이다 */
data class StopConfirmValueInfo(
    val stopId: UUID,
    val standardStopId: String,
    val arsNo: String?,
    val stopName: String,
    val grade: String?,
    val regionName: String?,
    val unitPrice: BigDecimal?,
    val unitPriceSource: String?,
)
