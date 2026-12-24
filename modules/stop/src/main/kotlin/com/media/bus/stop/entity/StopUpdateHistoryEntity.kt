package com.media.bus.stop.entity

import com.media.bus.common.entity.common.DateBaseEntity
import com.media.bus.common.entity.common.UuidV7
import com.media.bus.stop.dto.external.PublicApiStop
import com.media.bus.stop.entity.enums.ChangeSource
import org.jetbrains.exposed.v1.core.dao.id.EntityID
import org.jetbrains.exposed.v1.dao.java.UUIDEntityClass
import java.util.*

/** 정류소 변경 이력 Exposed DAO 엔티티 */
class StopUpdateHistoryEntity(
    id: EntityID<UUID>,
) : DateBaseEntity(id, StopUpdateHistoryTable) {

    companion object : UUIDEntityClass<StopUpdateHistoryEntity>(StopUpdateHistoryTable) {

        /** 정류소 변경 이력 생성 팩토리. */
        fun create(
            stop: StopEntity,
            changed: PublicApiStop,
            changeSource: ChangeSource,
        ): StopUpdateHistoryEntity = new(UuidV7.generate()) {
            this.stopId = stop.id
            this.oldStopName = stop.stopName
            this.newStopName = changed.stopName
            this.oldXCrd = stop.xCrd
            this.newXCrd = changed.xCrd
            this.oldYCrd = stop.yCrd
            this.newYCrd = changed.yCrd
            this.oldArsNo = stop.arsNo
            this.newArsNo = changed.arsNo
            this.oldStopsType = stop.stopsType
            this.newStopsType = changed.stopsType
            this.changeSource = changeSource
        }
    }

    var stopId by StopUpdateHistoryTable.stopId
    var oldStopName by StopUpdateHistoryTable.oldStopName
    var newStopName by StopUpdateHistoryTable.newStopName
    var oldXCrd by StopUpdateHistoryTable.oldXCrd
    var newXCrd by StopUpdateHistoryTable.newXCrd
    var oldYCrd by StopUpdateHistoryTable.oldYCrd
    var newYCrd by StopUpdateHistoryTable.newYCrd
    var oldArsNo by StopUpdateHistoryTable.oldArsNo
    var newArsNo by StopUpdateHistoryTable.newArsNo
    var oldStopsType by StopUpdateHistoryTable.oldStopsType
    var newStopsType by StopUpdateHistoryTable.newStopsType
    var changeSource by StopUpdateHistoryTable.changeSource
}
