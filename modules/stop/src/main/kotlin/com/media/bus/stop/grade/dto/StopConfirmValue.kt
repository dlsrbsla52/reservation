package com.media.bus.stop.grade.dto

import com.media.bus.stop.grade.entity.enums.SalesGrade
import com.media.bus.stop.grade.entity.enums.UnitPriceSource
import java.math.BigDecimal
import java.util.*

/** 부킹 확정에 복사할 정류장 값. 단가가 없으면 unitPrice와 unitPriceSource가 함께 비어 있다 */
data class StopConfirmValue(
    val stopId: UUID,
    val standardStopId: String,
    val arsNo: String?,
    val stopName: String,
    val grade: SalesGrade?,
    val regionName: String?,
    val unitPrice: BigDecimal?,
    val unitPriceSource: UnitPriceSource?,
)
