package com.media.bus.app.adapter

import com.media.bus.iam.port.StopConfirmLookupPort
import com.media.bus.iam.port.dto.stop.StopConfirmValueInfo
import com.media.bus.stop.grade.service.GradePriceService
import com.media.bus.stop.grade.service.ManagedStopQueryService
import com.media.bus.stop.service.StopService
import org.springframework.stereotype.Component
import java.time.LocalDate
import java.util.*
import com.media.bus.stop.grade.entity.enums.UnitPriceSource as StopUnitPriceSource

/** iam 부킹 확정 → stop 정류장 값(이름·등급·지역·단가) 어댑터. 정류장 예외 단가가 먼저이고, 없으면 기준일의 등급별 단가다 */
@Component
class IamStopConfirmLookupAdapter(
    private val stopService: StopService,
    private val managedStopQueryService: ManagedStopQueryService,
    private val gradePriceService: GradePriceService,
) : StopConfirmLookupPort {

    override fun findConfirmValues(stopIds: Collection<UUID>, date: LocalDate): Map<UUID, StopConfirmValueInfo> {
        val ids = stopIds.toSet()

        if (ids.isEmpty()) return emptyMap()

        return callProvider {
            val stops = stopService.getBusStopsByIds(ids)
            val managed = managedStopQueryService.findInfoByIds(ids)
            val regionNames = managedStopQueryService.findRegionNames(ids)
            val unitPrices = gradePriceService.findUnitPrices(ids, date)

            stops.associate { stop ->
                val price = stop.unitPrice?.let { it to STOP }
                    ?: unitPrices[stop.id]?.let { it.unitPrice to sourceName(it.source) }

                stop.id to StopConfirmValueInfo(
                    stopId = stop.id,
                    standardStopId = stop.stopId,
                    arsNo = stop.arsNo,
                    stopName = stop.stopName,
                    grade = managed[stop.id]?.grade?.name,
                    regionName = regionNames[stop.id],
                    unitPrice = price?.first,
                    unitPriceSource = price?.second,
                )
            }
        }
    }

    private fun sourceName(source: StopUnitPriceSource): String = when (source) {
        StopUnitPriceSource.STOP_PRICE -> STOP
        StopUnitPriceSource.GRADE_PRICE -> GRADE
    }

    private companion object {

        const val STOP = "STOP"
        const val GRADE = "GRADE"
    }
}
