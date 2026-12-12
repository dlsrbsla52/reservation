package com.media.bus.stop.dto.request

import com.media.bus.common.exceptions.BusinessException
import com.media.bus.stop.result.StopResult
import com.media.bus.stop.support.StopIdentity
import java.util.*

/** 정류소 단건 조회 검색 기준 */
sealed interface StopSearchCriteria {

    /** 대리키(UUID) 기준 조회 */
    data class ByPk(
        val pk: Set<UUID>,
    ) : StopSearchCriteria

    /** 표준 정류소 ID(stop_id, 9자리) 기준 조회 */
    data class ByStopId(
        val stopId: String,
    ) : StopSearchCriteria {

        init {
            StopIdentity.requireStandardStopId(stopId)
        }
    }

    /** 정류장 번호(ARS, 5자리) 기준 조회. 같은 번호를 쓰는 정류장이 여럿일 수 있다 */
    data class ByArsNo(
        val arsNo: String,
    ) : StopSearchCriteria {

        init {
            StopIdentity.requireArsNo(arsNo)
        }
    }

    /** 정류소 이름 전방 일치 조회 (idx_stop_name 인덱스 활용, 'text%' 패턴) */
    data class ByStopName(
        val stopName: String,
    ) : StopSearchCriteria {

        init {
            if (stopName.isBlank() || stopName.length > 200) {
                throw BusinessException(StopResult.INVALID_STOP_NAME_KEYWORD)
            }
        }
    }

    companion object {

        /** query param 네 값으로부터 검색 기준을 생성한다. pk → stopId → arsNo → stopName 순으로 먼저 있는 값을 쓴다. */
        fun of(
            pk: Set<UUID>?,
            stopId: String?,
            arsNo: String?,
            stopName: String?,
        ): StopSearchCriteria = when {
            pk != null -> ByPk(pk)
            stopId != null -> ByStopId(stopId)
            arsNo != null -> ByArsNo(arsNo)
            stopName != null -> ByStopName(stopName)
            else -> throw BusinessException(StopResult.SEARCH_KEY_REQUIRED)
        }
    }
}
