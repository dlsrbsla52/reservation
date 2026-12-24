package com.media.bus.app.adapter

import com.media.bus.iam.port.StopConfirmLookupPort
import com.media.bus.iam.port.dto.stop.StopConfirmValueInfo
import com.media.bus.stop.grade.dto.StopConfirmValue
import com.media.bus.stop.grade.service.StopConfirmQueryService
import org.springframework.stereotype.Component
import java.time.LocalDate
import java.util.*
import com.media.bus.stop.grade.entity.enums.UnitPriceSource as StopUnitPriceSource

/** iam 부킹 확정 → stop 정류장 값(이름·등급·지역·단가) 어댑터 */
@Component
class IamStopConfirmLookupAdapter(
    private val stopConfirmQueryService: StopConfirmQueryService,
) : StopConfirmLookupPort {

    override fun findConfirmValues(stopIds: Collection<UUID>, date: LocalDate): Map<UUID, StopConfirmValueInfo> {
        if (stopIds.isEmpty()) return emptyMap()

        return callProvider { stopConfirmQueryService.findConfirmValues(stopIds, date).mapValues { (_, value) -> toInfo(value) } }
    }

    private fun toInfo(value: StopConfirmValue) = StopConfirmValueInfo(
        stopId = value.stopId,
        standardStopId = value.standardStopId,
        arsNo = value.arsNo,
        stopName = value.stopName,
        grade = value.grade?.name,
        regionName = value.regionName,
        unitPrice = value.unitPrice,
        unitPriceSource = value.unitPriceSource?.let(::sourceName),
    )

    private fun sourceName(source: StopUnitPriceSource): String = when (source) {
        StopUnitPriceSource.STOP_PRICE -> "STOP"
        StopUnitPriceSource.GRADE_PRICE -> "GRADE"
    }
}
