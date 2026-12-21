package com.media.bus.iam.sales.zone.entity

import com.media.bus.common.entity.common.DateBaseEntity
import com.media.bus.common.entity.common.UuidV7
import com.media.bus.iam.sales.zone.entity.enums.ZoneType
import org.jetbrains.exposed.v1.core.dao.id.EntityID
import org.jetbrains.exposed.v1.dao.java.UUIDEntityClass
import java.time.OffsetDateTime
import java.time.ZoneId
import java.util.*

/** 판매 구역 Exposed DAO 엔티티 */
class SalesZoneEntity(
    id: EntityID<UUID>,
) : DateBaseEntity(id, SalesZoneTable) {

    companion object : UUIDEntityClass<SalesZoneEntity>(SalesZoneTable) {

        /** 구역을 만든다. 종류와 회사가 맞는지는 서비스가 먼저 확인한다 */
        fun create(
            name: String,
            zoneType: ZoneType,
            agencyId: UUID?,
            createdBy: UUID,
        ): SalesZoneEntity = new(UuidV7.generate()) {
            this.name = name
            this.zoneType = zoneType
            this.agencyId = agencyId
            this.createdBy = createdBy
            this.updatedBy = createdBy
        }
    }

    var name by SalesZoneTable.name
        private set
    var zoneType by SalesZoneTable.zoneType
        private set
    var agencyId by SalesZoneTable.agencyId
        private set
    var createdBy by SalesZoneTable.createdBy
        private set
    var updatedBy by SalesZoneTable.updatedBy
        private set

    /** 이름을 바꾼다 */
    fun rename(name: String, changedBy: UUID) {
        this.name = name
        this.updatedBy = changedBy
        this.updatedAt = OffsetDateTime.now(ZoneId.of("Asia/Seoul"))
    }
}
