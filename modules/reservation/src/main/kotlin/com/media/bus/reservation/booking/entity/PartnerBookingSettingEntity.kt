package com.media.bus.reservation.booking.entity

import org.jetbrains.exposed.v1.core.dao.id.EntityID
import org.jetbrains.exposed.v1.dao.Entity
import org.jetbrains.exposed.v1.dao.EntityClass
import java.time.OffsetDateTime
import java.util.*

/** 파트너 부킹 설정 Exposed DAO 엔티티. 행이 없으면 기본 유지 기간이 없는(만료 없음) 것으로 읽는다 */
class PartnerBookingSettingEntity(
    id: EntityID<Short>,
) : Entity<Short>(id) {

    companion object : EntityClass<Short, PartnerBookingSettingEntity>(PartnerBookingSettingTable) {

        /** 설정 행을 만든다. 행이 없을 때 처음 저장하면서 부른다 */
        fun create(
            defaultHoldDays: Int?,
            updatedBy: UUID?,
            now: OffsetDateTime,
        ): PartnerBookingSettingEntity = new(PartnerBookingSettingTable.SINGLE_ID) {
            this.defaultHoldDays = defaultHoldDays
            this.updatedBy = updatedBy
            this.updatedAt = now
        }
    }

    var defaultHoldDays by PartnerBookingSettingTable.defaultHoldDays
        private set
    var updatedBy by PartnerBookingSettingTable.updatedBy
        private set
    var updatedAt by PartnerBookingSettingTable.updatedAt
        private set

    /** 기본 유지 기간을 바꾼다. null이면 만료 없음 */
    fun change(
        defaultHoldDays: Int?,
        updatedBy: UUID,
        now: OffsetDateTime,
    ) {
        this.defaultHoldDays = defaultHoldDays
        this.updatedBy = updatedBy
        this.updatedAt = now
    }
}
