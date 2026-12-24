package com.media.bus.reservation.booking.entity

import com.media.bus.common.entity.common.BaseEntity
import com.media.bus.common.entity.common.UuidV7
import com.media.bus.reservation.booking.dto.ConfirmTerms
import org.jetbrains.exposed.v1.core.dao.id.EntityID
import org.jetbrains.exposed.v1.dao.java.UUIDEntityClass
import java.util.*

/** 확정 그룹 Exposed DAO 엔티티. 만든 뒤에는 바꾸지 않는다 */
class BookingConfirmGroupEntity(
    id: EntityID<UUID>,
) : BaseEntity(id) {

    companion object : UUIDEntityClass<BookingConfirmGroupEntity>(BookingConfirmGroupTable) {

        /** 확정 그룹 한 줄을 만든다. 확정 정보를 고쳐서 만들면 [previousGroupId]에 앞 그룹을 넣는다 */
        fun create(
            agencyId: UUID,
            terms: ConfirmTerms,
            confirmedBy: UUID,
            previousGroupId: UUID?,
        ): BookingConfirmGroupEntity = new(UuidV7.generate()) {
            this.agencyId = agencyId
            this.contractTargetId = terms.contractTargetId
            this.bookingDate = terms.bookingDate
            this.contractStartDate = terms.contractStartDate
            this.contractEndDate = terms.contractEndDate
            this.paymentType = terms.paymentType
            this.confirmedBy = confirmedBy
            this.previousGroupId = previousGroupId
        }
    }

    var agencyId by BookingConfirmGroupTable.agencyId
        private set
    var contractTargetId by BookingConfirmGroupTable.contractTargetId
        private set
    var bookingDate by BookingConfirmGroupTable.bookingDate
        private set
    var contractStartDate by BookingConfirmGroupTable.contractStartDate
        private set
    var contractEndDate by BookingConfirmGroupTable.contractEndDate
        private set
    var paymentType by BookingConfirmGroupTable.paymentType
        private set
    var confirmedBy by BookingConfirmGroupTable.confirmedBy
        private set
    var previousGroupId by BookingConfirmGroupTable.previousGroupId
        private set
    val createdAt by BookingConfirmGroupTable.createdAt
}
