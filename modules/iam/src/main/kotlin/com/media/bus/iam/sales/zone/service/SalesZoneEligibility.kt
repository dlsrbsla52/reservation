package com.media.bus.iam.sales.zone.service

import com.media.bus.iam.sales.zone.entity.enums.ZoneJudgement
import com.media.bus.iam.sales.zone.entity.enums.ZoneType
import java.util.*

/** 기준일에 적용 중인 구역 배정 하나 */
data class ZoneDistrictOnDate(
    val regionCode: String,
    val zoneType: ZoneType,
    val agencyId: UUID?,
) {

    /** 공통 구역이거나 그 회사의 파트너 구역이면 참이다 */
    fun isOpenTo(agencyId: UUID): Boolean = zoneType == ZoneType.COMMON || (zoneType == ZoneType.PARTNER && this.agencyId == agencyId)
}

/** 정류장 지역과 구역 배정으로 회사가 팔 수 있는지 판정한다 */
object SalesZoneEligibility {

    /** 지역 코드 목록(아래 → 위)이 없거나 비었으면 UNKNOWN_REGION이다 */
    fun judge(
        regionChain: List<String>?,
        districts: List<ZoneDistrictOnDate>,
        agencyId: UUID,
    ): ZoneJudgement {
        if (regionChain.isNullOrEmpty()) return ZoneJudgement.UNKNOWN_REGION

        val matched = districts.filter { it.regionCode in regionChain }

        return when {
            matched.isEmpty() -> ZoneJudgement.NO_ZONE
            matched.any { it.isOpenTo(agencyId) } -> ZoneJudgement.ALLOWED
            else -> ZoneJudgement.OTHER_ZONE
        }
    }
}
