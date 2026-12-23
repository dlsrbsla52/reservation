package com.media.bus.iam.sales.zone.entity

import com.media.bus.common.entity.common.BaseEntity
import com.media.bus.common.entity.common.UuidV7
import org.jetbrains.exposed.v1.core.dao.id.EntityID
import org.jetbrains.exposed.v1.dao.java.UUIDEntityClass
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneId
import java.util.*

/** 구역에 넣은 지역 Exposed DAO 엔티티 */
class SalesZoneDistrictEntity(
    id: EntityID<UUID>,
) : BaseEntity(id) {

    companion object : UUIDEntityClass<SalesZoneDistrictEntity>(SalesZoneDistrictTable) {

        /** 종료일 없이 계속 적용되는 배정을 만든다. 겹침 검사는 서비스가 모든 구역 행을 잠근 뒤 한다 */
        fun create(
            zoneId: UUID,
            regionCode: String,
            effectiveFrom: LocalDate,
            createdBy: UUID,
        ): SalesZoneDistrictEntity = new(UuidV7.generate()) {
            this.zoneId = zoneId
            this.regionCode = regionCode
            this.effectiveFrom = effectiveFrom
            this.effectiveTo = null
            this.createdBy = createdBy
            this.createdAt = OffsetDateTime.now(ZoneId.of("Asia/Seoul"))
        }
    }

    var zoneId by SalesZoneDistrictTable.zoneId
        private set
    var regionCode by SalesZoneDistrictTable.regionCode
        private set
    var effectiveFrom by SalesZoneDistrictTable.effectiveFrom
        private set
    var effectiveTo by SalesZoneDistrictTable.effectiveTo
        private set
    var createdBy by SalesZoneDistrictTable.createdBy
        private set
    var createdAt by SalesZoneDistrictTable.createdAt
        private set

    /** 마지막 적용일을 정한다 */
    fun endOn(date: LocalDate) {
        effectiveTo = date
    }
}
