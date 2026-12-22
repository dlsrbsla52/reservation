package com.media.bus.reservation.booking.entity

import com.media.bus.common.entity.common.BaseEntity
import com.media.bus.common.entity.common.UuidV7
import org.jetbrains.exposed.v1.core.dao.id.EntityID
import org.jetbrains.exposed.v1.dao.java.UUIDEntityClass
import java.time.LocalDate
import java.util.*

/** 승인 그룹 Exposed DAO 엔티티. 만든 뒤에는 바꾸지 않는다 */
class BookingApprovalGroupEntity(
    id: EntityID<UUID>,
) : BaseEntity(id) {

    companion object : UUIDEntityClass<BookingApprovalGroupEntity>(BookingApprovalGroupTable) {

        /** 승인 그룹 한 줄을 만든다. 승인 정보를 고쳐서 만들면 [previousGroupId]에 앞 그룹을 넣는다 */
        fun create(
            agencyId: UUID,
            contractTargetId: UUID,
            contractStartDate: LocalDate,
            contractEndDate: LocalDate,
            approvedBy: UUID,
            reason: String?,
            previousGroupId: UUID?,
        ): BookingApprovalGroupEntity = new(UuidV7.generate()) {
            this.agencyId = agencyId
            this.contractTargetId = contractTargetId
            this.contractStartDate = contractStartDate
            this.contractEndDate = contractEndDate
            this.approvedBy = approvedBy
            this.reason = reason
            this.previousGroupId = previousGroupId
        }
    }

    var agencyId by BookingApprovalGroupTable.agencyId
        private set
    var contractTargetId by BookingApprovalGroupTable.contractTargetId
        private set
    var contractStartDate by BookingApprovalGroupTable.contractStartDate
        private set
    var contractEndDate by BookingApprovalGroupTable.contractEndDate
        private set
    var approvedBy by BookingApprovalGroupTable.approvedBy
        private set
    var reason by BookingApprovalGroupTable.reason
        private set
    var previousGroupId by BookingApprovalGroupTable.previousGroupId
        private set
    val createdAt by BookingApprovalGroupTable.createdAt
}
