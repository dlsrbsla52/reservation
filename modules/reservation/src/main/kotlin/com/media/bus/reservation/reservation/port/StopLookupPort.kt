package com.media.bus.reservation.reservation.port

import com.media.bus.reservation.reservation.dto.response.StopInfo
import com.media.bus.reservation.reservation.dto.response.StopName
import java.util.*

/** 예약·계약 흐름이 쓰는 정류소 조회 포트. 없는 id는 결과에서 빠지고, 빈 입력이면 빈 리스트다 */
interface StopLookupPort {

    /** 목록과 상세에 보여 줄 번호와 이름을 한 번에 조회한다. */
    fun findStopNames(ids: Collection<UUID>): List<StopName>

    /** 예약·부킹·계약에 필요한 부킹 가능 여부와 단가까지 한 번에 조회한다. */
    fun findStopsForSale(ids: Collection<UUID>): List<StopInfo>
}
