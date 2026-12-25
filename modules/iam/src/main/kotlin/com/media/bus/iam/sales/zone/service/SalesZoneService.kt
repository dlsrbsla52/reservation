package com.media.bus.iam.sales.zone.service

import com.media.bus.common.exceptions.BusinessException
import com.media.bus.common.persistence.SQLSTATE_UNIQUE_VIOLATION
import com.media.bus.common.persistence.flushTranslating
import com.media.bus.common.result.type.CommonResult
import com.media.bus.common.time.SEOUL_ZONE
import com.media.bus.iam.auth.result.AuthResult
import com.media.bus.iam.port.RegionLookupPort
import com.media.bus.iam.sales.dto.Change
import com.media.bus.iam.sales.repository.SalesAgencyRepository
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
    private val regionPort: RegionLookupPort,
) {

    private val log = LoggerFactory.getLogger(javaClass)

    /** 구역을 이름순으로 돌려준다. 지역은 기준일에 적용 중이거나 그 뒤에 시작하는 것만 담는다 */
    @Transactional(readOnly = true)
    fun findAll(date: LocalDate): List<SalesZone> = viewOf(salesZoneRepository.findAllByName(), date)

    /** 앞뒤 공백을 뺀 이름으로 구역을 만든다 */
    @Transactional
    fun create(
        name: String,
        zoneType: ZoneType,
        agencyId: UUID?,
        adminId: UUID,
    ): SalesZone {
        val trimmed = trimmedName(name)
        if ((zoneType == ZoneType.PARTNER) != (agencyId != null)) throw BusinessException(AuthResult.SALES_ZONE_AGENCY_MISMATCH)
        if (agencyId != null && salesAgencyRepository.findById(agencyId) == null) throw BusinessException(AuthResult.SALES_AGENCY_NOT_FOUND)
        if (salesZoneRepository.existsByName(trimmed)) throw BusinessException(AuthResult.SALES_ZONE_NAME_DUPLICATED)

        val zone = SalesZoneEntity.create(trimmed, zoneType, agencyId, adminId)
        flushName()

        return viewOf(listOf(zone), today()).single()
    }

    /** 구역 행을 잠그고 앞뒤 공백을 뺀 이름으로 바꾼 뒤 전후 값을 돌려준다. 같은 이름이면 바꾸지 않는다 */
    @Transactional
    fun rename(
        zoneId: UUID,
        name: String,
        adminId: UUID,
    ): Change<SalesZone> {
        val zone = salesZoneRepository.findByIdForUpdate(zoneId) ?: throw BusinessException(AuthResult.SALES_ZONE_NOT_FOUND)
        val trimmed = trimmedName(name)
        if (salesZoneRepository.existsByName(trimmed, zoneId)) throw BusinessException(AuthResult.SALES_ZONE_NAME_DUPLICATED)

        val before = viewOf(listOf(zone), today()).single()

        if (before.name != trimmed) {
            zone.rename(trimmed, adminId)
            flushName()
        }

        return Change(before, before.copy(name = zone.name))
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
        val stored = salesZoneRepository.findDistrictsOverlapping(effectiveFrom, null)
        val current = districtsOf(zone)
        val regions = loadRegions(regionCodes, stored + current)

        requireActiveRegions(regionCodes, regions)
        requireDisjointRequest(regionCodes, regions)
        requireNoOverlap(regionCodes, stored, zones, regions)

        val before = viewOf(zone, current, regions)
        regionCodes.forEach { SalesZoneDistrictEntity.create(zoneId, it, effectiveFrom, adminId) }

        return Change(before, viewOf(zone, districtsOf(zone), regions))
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

        val regionCode = district.regionCode
        val previousFrom = district.effectiveFrom
        val previousTo = district.effectiveTo
        val removed = effectiveTo < previousFrom
        val stored = if (removed) emptyList() else salesZoneRepository.findDistrictsOverlapping(previousFrom, effectiveTo, districtId)
        val current = districtsOf(zone)
        val regions = loadRegions(listOf(regionCode), stored + current)
        val before = viewOf(zone, current, regions)

        if (removed) {
            district.delete()
        } else {
            requireNoOverlap(listOf(regionCode), stored, zones, regions)
            district.endOn(effectiveTo)
        }

        return SalesZoneDistrictEnd(
            before = before,
            after = viewOf(zone, districtsOf(zone), regions),
            regionCode = regionCode,
            previousEffectiveFrom = previousFrom,
            previousEffectiveTo = previousTo,
            removed = removed,
        )
    }

    /** 앞뒤 공백을 뺀다. 줄바꿈 없는 공백(U+00A0)만 있는 이름은 요청 검증을 통과하므로 여기서 거절한다 */
    private fun trimmedName(name: String): String = name.trim().ifEmpty { throw BusinessException(CommonResult.VALIDATION_FAIL) }

    /** 중복 검사와 저장 사이에 다른 요청이 같은 이름을 먼저 저장했으면 중복으로 알린다 */
    private fun flushName() = flushTranslating(SQLSTATE_UNIQUE_VIOLATION) { BusinessException(AuthResult.SALES_ZONE_NAME_DUPLICATED) }

    private fun requireActiveRegions(regionCodes: List<String>, regions: RegionTree) {
        val invalid = regionCodes.filterNot(regions::isActive)

        if (invalid.isNotEmpty()) {
            log.warn("[SalesZoneService] 사용 중이 아니거나 없는 지역 코드. codes={}", invalid)
            throw BusinessException(AuthResult.SALES_ZONE_REGION_INVALID)
        }
    }

    private fun requireDisjointRequest(regionCodes: List<String>, regions: RegionTree) {
        val overlapped = regionCodes.flatMapIndexed { index, first ->
            regionCodes.drop(index + 1).filter { regions.overlaps(first, it) }.map { first to it }
        }

        if (overlapped.isNotEmpty()) {
            val detail = overlapped.joinToString { (first, second) ->
                "${regions.label(first)}와 ${regions.label(second)}는 요청 안에서 겹칩니다."
            }
            throw BusinessException(SalesZoneOverlapResult(detail))
        }
    }

    private fun requireNoOverlap(
        codes: List<String>,
        stored: List<SalesZoneDistrictEntity>,
        zones: List<SalesZoneEntity>,
        regions: RegionTree,
    ) {
        val conflicts = codes.flatMap { code -> stored.filter { regions.overlaps(code, it.regionCode) }.map { code to it } }
        if (conflicts.isEmpty()) return

        val zoneNames = zones.associate { it.id.value to it.name }
        val detail = conflicts.joinToString { (code, district) ->
            "${regions.label(code)}는 '${zoneNames[district.zoneId]}' 구역의 ${regions.label(district.regionCode)}와 겹칩니다."
        }

        throw BusinessException(SalesZoneOverlapResult(detail))
    }

    /** 요청한 지역과 배정된 지역, 그 상위 지역을 한 번에 읽는다 */
    private fun loadRegions(codes: List<String>, districts: List<SalesZoneDistrictEntity>): RegionTree =
        RegionTree.load(codes + districts.map { it.regionCode }, regionPort::getRegionsByCodes)

    private fun today(): LocalDate = LocalDate.now(SEOUL_ZONE)

    private fun districtsOf(zone: SalesZoneEntity): List<SalesZoneDistrictEntity> =
        salesZoneRepository.findDistrictsFrom(listOf(zone.id.value), today())[zone.id.value].orEmpty()

    private fun viewOf(zones: List<SalesZoneEntity>, date: LocalDate): List<SalesZone> {
        val districts = salesZoneRepository.findDistrictsFrom(zones.map { it.id.value }, date)
        val codes = districts.values.flatten().map { it.regionCode }.toSet()
        val regions = RegionTree(if (codes.isEmpty()) emptyList() else regionPort.getRegionsByCodes(codes))
        val agencyNames = salesZoneRepository.findAgencyNames(zones.mapNotNull { it.agencyId })

        return zones.map { viewOf(it, districts[it.id.value].orEmpty(), regions, agencyNames) }
    }

    private fun viewOf(
        zone: SalesZoneEntity,
        districts: List<SalesZoneDistrictEntity>,
        regions: RegionTree,
        agencyNames: Map<UUID, String> = salesZoneRepository.findAgencyNames(listOfNotNull(zone.agencyId)),
    ): SalesZone = SalesZone(
        id = zone.id.value,
        name = zone.name,
        zoneType = zone.zoneType,
        agencyId = zone.agencyId,
        agencyName = zone.agencyId?.let { agencyNames[it] },
        districts = districts.map {
            SalesZoneDistrict(it.id.value, it.regionCode, regions.name(it.regionCode), it.effectiveFrom, it.effectiveTo)
        },
    )
}
