package com.media.bus.stop.region.repository

import com.media.bus.stop.region.entity.RegionEntity
import com.media.bus.stop.region.entity.RegionLevel
import com.media.bus.stop.region.entity.RegionTable
import org.jetbrains.exposed.v1.core.Op
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.dao.id.EntityID
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.inList
import org.springframework.stereotype.Repository

/** 시도·시군구 지역 Repository. 읽기만 한다 */
@Repository
class RegionRepository {

    /** 사용 중인 지역을 코드순으로 돌려준다. level·parentCode가 있으면 거른다 */
    fun findActive(level: RegionLevel?, parentCode: String?): List<RegionEntity> {
        var condition: Op<Boolean> = RegionTable.active eq true
        level?.let { condition = condition and (RegionTable.level eq it) }
        parentCode?.let { condition = condition and (RegionTable.parentCode eq it) }

        return RegionEntity.find { condition }.orderBy(RegionTable.id to SortOrder.ASC).toList()
    }

    /** 코드로 지역을 찾는다(사용 안 함 포함) */
    fun findByCode(code: String): RegionEntity? = RegionEntity.findById(code)

    /** 코드들로 지역을 한 번에 찾는다(사용 안 함 포함). 없는 코드는 빠진다 */
    fun findByCodes(codes: Collection<String>): List<RegionEntity> {
        if (codes.isEmpty()) return emptyList()

        return RegionEntity.find { RegionTable.id inList codes.map { EntityID(it, RegionTable) } }.toList()
    }

    /** 사용 중인 시도를 이름으로 찾는다 */
    fun findActiveSido(name: String): RegionEntity? =
        RegionEntity.find { (RegionTable.level eq RegionLevel.SIDO) and (RegionTable.name eq name) and (RegionTable.active eq true) }
            .firstOrNull()

    /** 시도 안의 사용 중인 시군구를 이름으로 찾는다 */
    fun findActiveSigungu(parentCode: String, name: String): RegionEntity? =
        RegionEntity.find {
            (RegionTable.level eq RegionLevel.SIGUNGU) and (RegionTable.parentCode eq parentCode) and
                (RegionTable.name eq name) and (RegionTable.active eq true)
        }.firstOrNull()
}
