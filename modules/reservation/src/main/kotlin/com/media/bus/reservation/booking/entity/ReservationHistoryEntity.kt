package com.media.bus.reservation.booking.entity

import com.media.bus.common.entity.common.BaseEntity
import com.media.bus.common.entity.common.UuidV7
import com.media.bus.reservation.booking.entity.enums.BookingAction
import com.media.bus.reservation.booking.entity.enums.BookingActorType
import com.media.bus.reservation.reservation.entity.ReservationEntity
import com.media.bus.reservation.reservation.entity.enums.ReservationStatus
import org.jetbrains.exposed.v1.core.dao.id.EntityID
import org.jetbrains.exposed.v1.dao.java.UUIDEntityClass
import java.time.OffsetDateTime
import java.util.*

/** 파트너 부킹 이력 Exposed DAO 엔티티 */
class ReservationHistoryEntity(
    id: EntityID<UUID>,
) : BaseEntity(id) {

    companion object : UUIDEntityClass<ReservationHistoryEntity>(ReservationHistoryTable) {

        /** 이력 한 줄을 만든다 */
        fun create(
            reservation: ReservationEntity,
            action: BookingAction,
            fromStatus: ReservationStatus?,
            toStatus: ReservationStatus,
            actorType: BookingActorType,
            actorId: UUID?,
            reason: String?,
            holdExpiresAt: OffsetDateTime?,
        ): ReservationHistoryEntity = new(UuidV7.generate()) {
            this.reservation = reservation
            this.action = action
            this.fromStatus = fromStatus
            this.toStatus = toStatus
            this.actorType = actorType
            this.actorId = actorId
            this.reason = reason
            this.holdExpiresAt = holdExpiresAt
        }
    }

    var reservation by ReservationEntity referencedOn ReservationHistoryTable.reservationId
        private set
    var action by ReservationHistoryTable.action
        private set
    var fromStatus by ReservationHistoryTable.fromStatus
        private set
    var toStatus by ReservationHistoryTable.toStatus
        private set
    var actorType by ReservationHistoryTable.actorType
        private set
    var actorId by ReservationHistoryTable.actorId
        private set
    var reason by ReservationHistoryTable.reason
        private set
    var holdExpiresAt by ReservationHistoryTable.holdExpiresAt
        private set
    val createdAt by ReservationHistoryTable.createdAt
}
