package com.media.bus.iam.sales.zone.service

import com.media.bus.iam.sales.zone.entity.enums.ZoneJudgement
import com.media.bus.iam.sales.zone.repository.SalesZoneRepository
import java.time.LocalDate
import java.util.*

/** 정류장들의 구역 판정을 한 번의 조회로 돌려주는 서비스 */
class SalesZoneQueryService(
    private val salesZoneRepository: SalesZoneRepository,
) {

    /** 요청한 정류장은 모두 결과에 있다. 지역이 맵에 없으면 UNKNOWN_REGION이다 */
    fun judge(
        agencyId: UUID,
        regionChains: Map<UUID, List<String>>,
        stopIds: Collection<UUID>,
        date: LocalDate,
    ): Map<UUID, ZoneJudgement> = TODO()

    /** 정류장마다 다른 회사로 판정한다. key는 부킹 ID다 */
    fun judgeAll(targets: Map<UUID, ZoneTarget>, date: LocalDate): Map<UUID, ZoneJudgement> = TODO()
}
