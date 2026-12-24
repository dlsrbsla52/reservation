package com.media.bus.iam.sales.zone.service

import com.media.bus.common.exceptions.BusinessException
import com.media.bus.common.persistence.SQLSTATE_UNIQUE_VIOLATION
import com.media.bus.common.persistence.flushTranslating
import com.media.bus.iam.auth.result.AuthResult
import com.media.bus.iam.port.StopAdminPort
import com.media.bus.iam.sales.dto.Change
import com.media.bus.iam.sales.repository.SalesAgencyRepository
import com.media.bus.iam.sales.service.SalesCalendar
import com.media.bus.iam.sales.zone.dto.SalesZone
import com.media.bus.iam.sales.zone.dto.SalesZoneDistrict
import com.media.bus.iam.sales.zone.dto.SalesZoneDistrictEnd
import com.media.bus.iam.sales.zone.entity.SalesZoneDistrictEntity
import com.media.bus.iam.sales.zone.entity.SalesZoneEntity
import com.media.bus.iam.sales.zone.entity.enums.ZoneType
import com.media.bus.iam.sales.zone.repository.SalesZoneRepository
import com.media.bus.iam.sales.zone.result.SalesZoneOverlapResult
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.LocalDate
import java.util.*

/** 판매 구역을 만들고 지역을 넣고 빼는 서비스 */
@Service
class SalesZoneService(
    private val salesZoneRepository: SalesZoneRepository,
    private val salesAgencyRepository: SalesAgencyRepository,
    private val regionPort: StopAdminPort,
) {

    private val log = LoggerFactory.getLogger(javaClass)

    /** 구역을 이름순으로 돌려준다. 지역은 기준일에 적용 중이거나 그 뒤에 시작하는 것만 담는다 */
    @Transactional(readOnly = true)
    fun findAll(date: LocalDate): List<SalesZone> = viewOf(salesZoneRepository.findAllByName(), date)

    @Transactional
    fun create(
        name: String,
        zoneType: ZoneType,
        agencyId: UUID?,
        adminId: UUID,
    ): SalesZone {
        if ((zoneType == ZoneType.PARTNER) != (agencyId != null)) throw BusinessException(AuthResult.SALES_ZONE_AGENCY_MISMATCH)
        if (agencyId != null && salesAgencyRepository.findById(agencyId) == null) throw BusinessException(AuthResult.SALES_AGENCY_NOT_FOUND)
        if (salesZoneRepository.existsByName(name)) throw BusinessException(AuthResult.SALES_ZONE_NAME_DUPLICATED)

        val zone = SalesZoneEntity.create(name, zoneType, agencyId, adminId)
        flushName()

        return viewOf(zone)
    }

    @Transactional
    fun rename(
        zoneId: UUID,
        name: String,
        adminId: UUID,
    ): Change<SalesZone> {
        val zone = salesZoneRepository.findById(zoneId) ?: throw BusinessException(AuthResult.SALES_ZONE_NOT_FOUND)
        if (salesZoneRepository.existsByName(name, zoneId)) throw BusinessException(AuthResult.SALES_ZONE_NAME_DUPLICATED)

        val before = viewOf(zone)
        zone.rename(name, adminId)
        flushName()

        return Change(before, viewOf(zone))
    }

    /** 지역을 모두 넣거나 하나도 넣지 않는다. 모든 구역 행을 잠근 뒤 한 건씩 처리한다 */
    @Transactional
    fun addDistricts(
        zoneId: UUID,
        regionCodes: List<String>,
        effectiveFrom: LocalDate,
        adminId: UUID,
    ): Change<SalesZone> {
        val zones = salesZoneRepository.lockAll()
        val zone = zones.firstOrNull { it.id.value == zoneId } ?: throw BusinessException(AuthResult.SALES_ZONE_NOT_FOUND)
        val regionNames = requireActiveRegions(regionCodes)
        requireDisjointRequest(regionCodes, regionNames)
        requireNoOverlap(
            codes = regionCodes,
            stored = salesZoneRepository.findDistrictsOverlapping(effectiveFrom, null),
            zoneNames = zones.associate { it.id.value to it.name },
        )

        val before = viewOf(zone)
        regionCodes.forEach { SalesZoneDistrictEntity.create(zoneId, it, effectiveFrom, adminId) }

        return Change(before, viewOf(zone))
    }

    /** 마지막 적용일을 정한다. 시작일보다 앞이면 배정을 지운다 */
    @Transactional
    fun endDistrict(
        zoneId: UUID,
        districtId: UUID,
        effectiveTo: LocalDate,
        adminId: UUID,
    ): SalesZoneDistrictEnd {
        val zones = salesZoneRepository.lockAll()
        val zone = zones.firstOrNull { it.id.value == zoneId } ?: throw BusinessException(AuthResult.SALES_ZONE_NOT_FOUND)
        val district = salesZoneRepository.findDistrictById(districtId)?.takeIf { it.zoneId == zoneId }
            ?: throw BusinessException(AuthResult.SALES_ZONE_DISTRICT_NOT_FOUND)

        val before = viewOf(zone)
        val regionCode = district.regionCode
        val removed = effectiveTo < district.effectiveFrom

        if (removed) {
            district.delete()
        } else {
            requireNoOverlap(
                codes = listOf(district.regionCode),
                stored = salesZoneRepository.findDistrictsOverlapping(district.effectiveFrom, effectiveTo, district.id.value),
                zoneNames = zones.associate { it.id.value to it.name },
            )
            district.endOn(effectiveTo)
        }

        return SalesZoneDistrictEnd(before, viewOf(zone), regionCode, removed)
    }

    /** 중복 검사와 저장 사이에 다른 요청이 같은 이름을 먼저 저장했으면 중복으로 알린다 */
    private fun flushName() = flushTranslating(SQLSTATE_UNIQUE_VIOLATION) { BusinessException(AuthResult.SALES_ZONE_NAME_DUPLICATED) }

    private fun requireActiveRegions(regionCodes: List<String>): Map<String, String> {
        val regions = regionPort.getRegionsByCodes(regionCodes.toSet()).associateBy { it.code }
        val invalid = regionCodes.filter { regions[it]?.active != true }

        if (invalid.isNotEmpty()) {
            log.warn("[SalesZoneService] 사용 중이 아니거나 없는 지역 코드. codes={}", invalid)
            throw BusinessException(AuthResult.SALES_ZONE_REGION_INVALID)
        }

        return regions.mapValues { it.value.name }
    }

    private fun requireDisjointRequest(regionCodes: List<String>, regionNames: Map<String, String>) {
        val lineages = lineagesOf(regionCodes)
        val overlapped = regionCodes.flatMapIndexed { index, first ->
            regionCodes.drop(index + 1).filter { overlaps(first, it, lineages) }.map { first to it }
        }

        if (overlapped.isNotEmpty()) {
            val detail = overlapped.joinToString { (first, second) ->
                "${regionLabel(first, regionNames)}와 ${regionLabel(second, regionNames)}는 요청 안에서 겹칩니다."
            }
            throw BusinessException(SalesZoneOverlapResult(detail))
        }
    }

    private fun requireNoOverlap(
        codes: List<String>,
        stored: List<SalesZoneDistrictEntity>,
        zoneNames: Map<UUID, String>,
    ) {
        val lineages = lineagesOf(codes + stored.map { it.regionCode })
        val conflicts = codes.flatMap { code -> stored.filter { overlaps(code, it.regionCode, lineages) }.map { code to it } }
        if (conflicts.isEmpty()) return

        val names = regionPort.getRegionsByCodes((conflicts.flatMap { listOf(it.first, it.second.regionCode) }).toSet()).associate {
            it.code to
                it.name
        }
        val detail = conflicts.joinToString { (code, district) ->
            "${regionLabel(code, names)}는 '${zoneNames[district.zoneId]}' 구역의 ${regionLabel(district.regionCode, names)}와 겹칩니다."
        }

        throw BusinessException(SalesZoneOverlapResult(detail))
    }

    /** 지역마다 자기 코드와 모든 상위 지역 코드를 모은다. stop 포트가 준 상위 코드를 따라 올라간다 */
    private fun lineagesOf(codes: Collection<String>): Map<String, Set<String>> {
        val parents = mutableMapOf<String, String?>()
        var pending = codes.toSet()

        while (pending.isNotEmpty()) {
            val found = regionPort.getRegionsByCodes(pending).associate { it.code to it.parentCode }
            pending.forEach { parents[it] = found[it] }
            pending = found.values.filterNotNull().filterNot(parents::containsKey).toSet()
        }

        return codes.associateWith { lineageOf(it, parents) }
    }

    private fun lineageOf(code: String, parents: Map<String, String?>): Set<String> {
        val lineage = linkedSetOf(code)
        var parent = parents[code]
        while (parent != null && lineage.add(parent)) parent = parents[parent]

        return lineage
    }

    /** 두 지역이 같거나 한쪽이 부모 사슬로 다른 쪽을 품으면 참이다 */
    private fun overlaps(
        first: String,
        second: String,
        lineages: Map<String, Set<String>>,
    ): Boolean = first in lineages[second].orEmpty() || second in lineages[first].orEmpty()

    private fun regionLabel(code: String, names: Map<String, String>): String = names[code]?.let { "$it($code)" } ?: code

    private fun viewOf(zone: SalesZoneEntity): SalesZone = viewOf(listOf(zone), LocalDate.now(SalesCalendar.ZONE)).single()

    private fun viewOf(zones: List<SalesZoneEntity>, date: LocalDate): List<SalesZone> {
        val districts = salesZoneRepository.findDistrictsFrom(zones.map { it.id.value }, date)
        val districtCodes = districts.values.flatten().map { it.regionCode }.toSet()
        val regionNames = if (districtCodes.isEmpty()) emptyMap() else regionPort.getRegionsByCodes(districtCodes).associate {
            it.code to it.name
        }
        val agencyNames = salesZoneRepository.findAgencyNames(zones.mapNotNull { it.agencyId })

        return zones.map { zone ->
            SalesZone(
                id = zone.id.value,
                name = zone.name,
                zoneType = zone.zoneType,
                agencyId = zone.agencyId,
                agencyName = zone.agencyId?.let { agencyNames[it] },
                districts = districts[zone.id.value].orEmpty().map {
                    SalesZoneDistrict(it.id.value, it.regionCode, regionNames[it.regionCode] ?: it.regionCode, it.effectiveFrom, it.effectiveTo)
                },
            )
        }
    }
}
