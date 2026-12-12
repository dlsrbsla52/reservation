package com.media.bus.iam.sales.entity

import com.media.bus.common.entity.common.DateBaseEntity
import com.media.bus.common.entity.common.UuidV7
import com.media.bus.iam.sales.entity.enums.SalesAgencyStatus
import org.jetbrains.exposed.v1.core.dao.id.EntityID
import org.jetbrains.exposed.v1.dao.java.UUIDEntityClass
import java.time.OffsetDateTime
import java.time.ZoneId
import java.util.*

/** 대행사(파트너사) Exposed DAO 엔티티 */
class SalesAgencyEntity(
    id: EntityID<UUID>,
) : DateBaseEntity(id, SalesAgencyTable) {

    companion object : UUIDEntityClass<SalesAgencyEntity>(SalesAgencyTable) {

        /** 거래 중 상태로 대행사를 만든다 */
        fun create(name: String, createdBy: UUID): SalesAgencyEntity = new(UuidV7.generate()) {
            this.name = name
            this.status = SalesAgencyStatus.ACTIVE
            this.createdBy = createdBy
            this.updatedBy = createdBy
        }
    }

    var name by SalesAgencyTable.name
    var status by SalesAgencyTable.status
    var createdBy by SalesAgencyTable.createdBy
    var updatedBy by SalesAgencyTable.updatedBy

    /** 이름과 거래 상태를 바꾼다 */
    fun change(
        name: String,
        status: SalesAgencyStatus,
        changedBy: UUID,
    ) {
        this.name = name
        this.status = status
        this.updatedBy = changedBy
        this.updatedAt = OffsetDateTime.now(ZoneId.of("Asia/Seoul"))
    }
}
