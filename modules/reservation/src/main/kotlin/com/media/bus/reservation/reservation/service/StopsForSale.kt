package com.media.bus.reservation.reservation.service

import com.media.bus.common.result.Result
import com.media.bus.reservation.reservation.dto.response.StopInfo
import java.util.*

/** 신청 묶음의 정류소를 한 번에 조회한 결과. 실패하면 정류소마다 돌려줄 코드가 담긴다 */
sealed interface StopsForSale {

    /** 없는 정류소는 맵에 없다 */
    data class Found(
        val stops: Map<UUID, StopInfo>,
    ) : StopsForSale

    data class Failed(
        val result: Result,
    ) : StopsForSale
}
