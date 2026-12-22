package com.media.bus.iam.sales.zone.service

import com.media.bus.iam.sales.zone.entity.enums.ZoneJudgement
import com.media.bus.iam.sales.zone.repository.SalesZoneRepository
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.LocalDate
import java.util.*

/** 정류장들의 구역 판정을 한 번의 조회로 돌려주는 서비스 */
@Service
class SalesZoneQueryService(
    private val salesZoneRepository: SalesZoneRepository,
) {

    /** 요청한 정류장은 모두 결과에 있다. 지역이 맵에 없으면 UNKNOWN_REGION이다 */
    @Transactional(readOnly = true)
    fun judge(
        agencyId: UUID,
        regionChains: Map<UUID, List<String>>,
        stopIds: Collection<UUID>,
        date: LocalDate,
    ): Map<UUID, ZoneJudgement> = judgeTargets(stopIds.associateWith { ZoneTarget(agencyId, regionChains[it]) }, date)

    /** 정류장마다 다른 회사로 판정한다. key는 부킹 ID다 */
    @Transactional(readOnly = true)
    fun judgeAll(targets: Map<UUID, ZoneTarget>, date: LocalDate): Map<UUID, ZoneJudgement> = judgeTargets(targets, date)

    private fun judgeTargets(targets: Map<UUID, ZoneTarget>, date: LocalDate): Map<UUID, ZoneJudgement> {
        val chainCodes = targets.values.flatMap { it.regionChain.orEmpty() }.toSet()
        val districts = salesZoneRepository.findDistrictsOnDate(chainCodes, date)
        val zones = salesZoneRepository.findZonesByIds(districts.map { it.zoneId }.toSet()).associateBy { it.id.value }
        val onDate = districts.mapNotNull { district ->
            zones[district.zoneId]?.let { ZoneDistrictOnDate(district.regionCode, it.zoneType, it.agencyId) }
        }

        return targets.mapValues { (_, target) -> SalesZoneEligibility.judge(target.regionChain, onDate, target.agencyId) }
    }
}
