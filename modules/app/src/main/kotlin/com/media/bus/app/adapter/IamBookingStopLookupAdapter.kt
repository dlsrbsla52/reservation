package com.media.bus.app.adapter

import com.media.bus.iam.port.BookingStopLookupPort
import com.media.bus.iam.port.dto.stop.BookingStopInfo
import com.media.bus.iam.port.dto.stop.ManagedStopInfo
import com.media.bus.iam.port.dto.stop.StopConfirmValueInfo
import com.media.bus.stop.grade.dto.BookingStopView
import com.media.bus.stop.grade.dto.StopConfirmValue
import com.media.bus.stop.grade.service.ManagedStopQueryService
import com.media.bus.stop.grade.service.StopConfirmQueryService
import org.springframework.stereotype.Component
import java.time.LocalDate
import java.util.*
import com.media.bus.stop.grade.entity.enums.UnitPriceSource as StopUnitPriceSource

/** iam 부킹 기능 → stop 정류장 값(표준 ID·좌표·이름·등급·지역·단가) 어댑터 */
@Component
class IamBookingStopLookupAdapter(
    private val stopConfirmQueryService: StopConfirmQueryService,
    private val managedStopQueryService: ManagedStopQueryService,
) : BookingStopLookupPort {

    override fun findBookingStops(stopIds: Collection<UUID>): Map<UUID, BookingStopInfo> {
        if (stopIds.isEmpty()) return emptyMap()

        return callProvider { stopConfirmQueryService.findBookingStops(stopIds).mapValues { (_, stop) -> toBookingStop(stop) } }
    }

    override fun getManagedStopInfos(stopIds: Collection<UUID>): Map<UUID, ManagedStopInfo> {
        if (stopIds.isEmpty()) return emptyMap()

        return callProvider {
            managedStopQueryService.findInfoByIds(stopIds).mapValues { (_, info) -> ManagedStopInfo(info.grade?.name, info.bookable) }
        }
    }

    override fun findConfirmValues(stopIds: Collection<UUID>, date: LocalDate): Map<UUID, StopConfirmValueInfo> {
        if (stopIds.isEmpty()) return emptyMap()

        return callProvider { stopConfirmQueryService.findConfirmValues(stopIds, date).mapValues { (_, value) -> toInfo(value) } }
    }

    private fun toBookingStop(stop: BookingStopView) = BookingStopInfo(
        standardStopId = stop.standardStopId,
        xCrd = stop.xCrd,
        yCrd = stop.yCrd,
        grade = stop.grade?.name,
        regionName = stop.regionName,
    )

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
