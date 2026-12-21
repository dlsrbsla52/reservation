package com.media.bus.app.adapter

import com.media.bus.reservation.reservation.dto.response.StopInfo
import com.media.bus.reservation.reservation.port.StopLookupPort
import com.media.bus.stop.dto.request.StopSearchCriteria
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

    override fun getStopByPk(pk: Set<UUID>): List<StopInfo> = callProvider {
        toStopInfos(stopService.getBusStop(StopSearchCriteria.ByPk(pk)))
    }

    override fun getStopsByPks(pks: Collection<UUID>): List<StopInfo> {
        if (pks.isEmpty()) return emptyList()

        return callProvider { toStopInfos(stopService.getBusStopsByIds(pks)) }
    }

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
