package com.media.bus.iam.sales.zone.repository

import com.media.bus.iam.sales.entity.SalesAgencyEntity
import com.media.bus.iam.sales.zone.entity.SalesZoneDistrictEntity
import com.media.bus.iam.sales.zone.entity.SalesZoneDistrictTable
import com.media.bus.iam.sales.zone.entity.SalesZoneEntity
import com.media.bus.iam.sales.zone.entity.SalesZoneTable
import org.jetbrains.exposed.v1.core.Op
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.greaterEq
import org.jetbrains.exposed.v1.core.inList
import org.jetbrains.exposed.v1.core.isNull
import org.jetbrains.exposed.v1.core.lessEq
import org.jetbrains.exposed.v1.core.neq
import org.jetbrains.exposed.v1.core.or
import org.springframework.stereotype.Repository
import java.time.LocalDate
import java.util.*

/** 판매 구역과 구역 지역 저장소 */
@Repository
class SalesZoneRepository {

    /** 구역 행 하나를 잠그고 읽는다. 이 잠금을 잡은 뒤에는 다른 구역 행을 잠그지 않는다(lockAll과 교착하지 않게) */
    fun findByIdForUpdate(id: UUID): SalesZoneEntity? = SalesZoneEntity.find { SalesZoneTable.id eq id }.forUpdate().firstOrNull()

    /** 모든 구역 행을 ID 순으로 잠그고 읽는다. 지역 배정은 이 잠금을 잡은 요청만 한 건씩 처리한다 */
    fun lockAll(): List<SalesZoneEntity> = SalesZoneEntity.all().orderBy(SalesZoneTable.id to SortOrder.ASC).forUpdate().toList()

    /** 구역을 이름순으로 돌려준다 */
    fun findAllByName(): List<SalesZoneEntity> = SalesZoneEntity.all().orderBy(SalesZoneTable.name to SortOrder.ASC).toList()

    /** 다른 구역이 같은 이름을 쓰는지 확인한다 */
    fun existsByName(name: String, excludeId: UUID? = null): Boolean =
        SalesZoneEntity.find {
            if (excludeId == null) SalesZoneTable.name eq name else (SalesZoneTable.name eq name) and (SalesZoneTable.id neq excludeId)
        }.limit(1).any()

    fun findDistrictById(id: UUID): SalesZoneDistrictEntity? = SalesZoneDistrictEntity.findById(id)

    /** 구역들의 지역을 기준일에 적용 중이거나 그 뒤에 시작하는 것만 구역별로 돌려준다 */
    fun findDistrictsFrom(zoneIds: Collection<UUID>, date: LocalDate): Map<UUID, List<SalesZoneDistrictEntity>> {
        if (zoneIds.isEmpty()) return emptyMap()

        return SalesZoneDistrictEntity.find { (SalesZoneDistrictTable.zoneId inList zoneIds) and notEndedBefore(date) }
            .orderBy(SalesZoneDistrictTable.regionCode to SortOrder.ASC, SalesZoneDistrictTable.effectiveFrom to SortOrder.ASC)
            .groupBy { it.zoneId }
    }

    /** 기간이 [from, to](to가 없으면 계속)와 겹치는 배정을 돌려준다. excludeId는 뺀다 */
    fun findDistrictsOverlapping(
        from: LocalDate,
        to: LocalDate?,
        excludeId: UUID? = null,
    ): List<SalesZoneDistrictEntity> {
        val startsInTime: Op<Boolean> = if (to == null) Op.TRUE else SalesZoneDistrictTable.effectiveFrom lessEq to
        val condition = startsInTime and notEndedBefore(from)

        return SalesZoneDistrictEntity.find { if (excludeId == null) condition else condition and (SalesZoneDistrictTable.id neq excludeId) }
            .toList()
    }

    /** 기준일에 적용 중인 배정 가운데 지역 코드가 codes에 드는 것을 돌려준다 */
    fun findDistrictsOnDate(codes: Collection<String>, date: LocalDate): List<SalesZoneDistrictEntity> {
        if (codes.isEmpty()) return emptyList()

        return SalesZoneDistrictEntity.find {
            (SalesZoneDistrictTable.regionCode inList codes) and (SalesZoneDistrictTable.effectiveFrom lessEq date) and notEndedBefore(date)
        }.toList()
    }

    fun findZonesByIds(ids: Collection<UUID>): List<SalesZoneEntity> = if (ids.isEmpty()) emptyList() else SalesZoneEntity.forIds(
        ids.toList(),
    ).toList()

    /** 회사 이름을 ID별로 돌려준다 */
    fun findAgencyNames(agencyIds: Collection<UUID>): Map<UUID, String> =
        if (agencyIds.isEmpty()) emptyMap() else SalesAgencyEntity.forIds(agencyIds.toList()).associate { it.id.value to it.name }

    private fun notEndedBefore(date: LocalDate): Op<Boolean> =
        SalesZoneDistrictTable.effectiveTo.isNull() or (SalesZoneDistrictTable.effectiveTo greaterEq date)
}
