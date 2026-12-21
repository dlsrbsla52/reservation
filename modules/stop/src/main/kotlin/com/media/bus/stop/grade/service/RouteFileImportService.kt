package com.media.bus.stop.grade.service

import com.media.bus.stop.grade.dto.RouteFileImportResult
import com.media.bus.stop.grade.dto.RouteFileStopRow
import com.media.bus.stop.repository.StopRepository
import java.util.*

/** 노선정류소 파일에서 DB에 없는 정류장만 넣는 서비스 */
class RouteFileImportService(
    private val stopRepository: StopRepository,
) {

    /** 줄이 없거나 1,000줄을 넘으면 S0026이고, 형식이 다른 줄은 이유와 함께 돌려준다 */
    fun importStops(rows: List<RouteFileStopRow>, adminId: UUID): RouteFileImportResult = TODO()
}
