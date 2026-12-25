package com.media.bus.iam.sales.zone

import com.media.bus.common.exceptions.BusinessException
import com.media.bus.iam.port.RegionLookupPort
import com.media.bus.iam.port.dto.stop.RegionInfo
import com.media.bus.iam.sales.regionPortOf
import com.media.bus.iam.sales.repository.SalesAgencyRepository
import com.media.bus.iam.sales.zone.entity.SalesZoneDistrictTable
import com.media.bus.iam.sales.zone.entity.SalesZoneTable
import com.media.bus.iam.sales.zone.entity.enums.ZoneType
import com.media.bus.iam.sales.zone.repository.SalesZoneRepository
import com.media.bus.iam.sales.zone.service.SalesZoneService
import org.jetbrains.exposed.v1.jdbc.insertAndGetId
import java.time.LocalDate
import java.util.*

val ZONE_TEST_REGIONS: List<RegionInfo> = listOf(
    RegionInfo("11", "가람도", RegionInfo.SIDO, null, true),
    RegionInfo("11110", "너울구", RegionInfo.SIGUNGU, "11", true),
    RegionInfo("11140", "도담구", RegionInfo.SIGUNGU, "11", true),
    RegionInfo("11990", "폐지구", RegionInfo.SIGUNGU, "11", false),
    RegionInfo("41", "라온도", RegionInfo.SIDO, null, true),
    RegionInfo("41110", "마루시", RegionInfo.SIGUNGU, "41", true),
    RegionInfo("41111", "바람구", "GU", "41110", true),
    RegionInfo("41113", "새벽구", "GU", "41110", true),
    RegionInfo("41130", "아름시", RegionInfo.SIGUNGU, "41", true),
)

/** 저장소를 실제 객체로 묶은 판매 구역 서비스. 지역 확인은 regionPort가 한다 */
fun salesZoneService(regionPort: RegionLookupPort = regionPortOf(ZONE_TEST_REGIONS)): SalesZoneService =
    SalesZoneService(SalesZoneRepository(), SalesAgencyRepository(), regionPort)

/** 서비스를 거치지 않고 구역 행을 넣는다. 트랜잭션 안에서 부른다 */
fun insertZone(
    zoneType: ZoneType,
    agencyId: UUID? = null,
    name: String = "구역-${UUID.randomUUID().toString().take(8)}",
): UUID = SalesZoneTable.insertAndGetId {
    it[SalesZoneTable.name] = name
    it[SalesZoneTable.zoneType] = zoneType
    it[SalesZoneTable.agencyId] = agencyId
    it[createdBy] = UUID.randomUUID()
    it[updatedBy] = UUID.randomUUID()
}.value

/** 서비스를 거치지 않고 지역 배정 행을 넣는다. 트랜잭션 안에서 부른다 */
fun insertDistrict(
    zoneId: UUID,
    regionCode: String,
    effectiveFrom: LocalDate,
    effectiveTo: LocalDate? = null,
): UUID = SalesZoneDistrictTable.insertAndGetId {
    it[SalesZoneDistrictTable.zoneId] = zoneId
    it[SalesZoneDistrictTable.regionCode] = regionCode
    it[SalesZoneDistrictTable.effectiveFrom] = effectiveFrom
    it[SalesZoneDistrictTable.effectiveTo] = effectiveTo
    it[createdBy] = UUID.randomUUID()
}.value

/** 업무 예외로 거절되면 그 예외를, 거절되지 않으면 null을 돌려준다. 다른 예외는 그대로 나간다 */
fun rejectionOf(block: () -> Unit): BusinessException? =
    try {
        block()
        null
    } catch (e: BusinessException) {
        e
    }
