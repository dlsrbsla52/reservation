package com.media.bus.app.adapter

import com.media.bus.reservation.reservation.dto.response.StopInfo
import com.media.bus.reservation.reservation.dto.response.StopName
import com.media.bus.reservation.reservation.port.StopLookupPort
import com.media.bus.stop.dto.response.BusStopResponse
import com.media.bus.stop.grade.service.ManagedStopQueryService
import com.media.bus.stop.service.StopService
import org.springframework.stereotype.Component
import java.util.*

/** reservation → stop 정류소 조회 어댑터 */
@Component
class ReservationStopLookupAdapter(
    private val stopService: StopService,
    private val managedStopQueryService: ManagedStopQueryService,
) : StopLookupPort {

    override fun findStopNames(ids: Collection<UUID>): List<StopName> {
        if (ids.isEmpty()) return emptyList()

        return callProvider { stopService.getBusStopsByIds(ids).map(::toStopName) }
    }

    override fun findStopsForSale(ids: Collection<UUID>): List<StopInfo> {
        if (ids.isEmpty()) return emptyList()

        return callProvider { toStopInfos(stopService.getBusStopsByIds(ids)) }
    }

    private fun toStopName(stop: BusStopResponse) = StopName(
        id = stop.id,
        stopId = stop.stopId,
        stopName = stop.stopName,
        arsNo = stop.arsNo,
    )

    private fun toStopInfos(stops: List<BusStopResponse>): List<StopInfo> {
        val infos = managedStopQueryService.findInfoByIds(stops.map { it.id })

        return stops.map { toStopInfo(it, infos[it.id]?.bookable == true) }
    }

    private fun toStopInfo(stop: BusStopResponse, bookable: Boolean) = StopInfo(
        id = stop.id,
        stopId = stop.stopId,
        stopName = stop.stopName,
        arsNo = stop.arsNo,
        bookable = bookable,
        unitPrice = stop.unitPrice,
    )
}
