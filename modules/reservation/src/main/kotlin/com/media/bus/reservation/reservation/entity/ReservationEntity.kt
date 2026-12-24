package com.media.bus.reservation.reservation.entity

import com.media.bus.common.entity.common.DateBaseEntity
import com.media.bus.common.entity.common.UuidV7
import com.media.bus.reservation.reservation.entity.enums.BookingChannel
import com.media.bus.reservation.reservation.entity.enums.ReservationStatus
import com.media.bus.reservation.slot.SlotRef
import org.jetbrains.exposed.v1.core.dao.id.EntityID
import org.jetbrains.exposed.v1.dao.java.UUIDEntityClass
import java.time.LocalDate
import java.time.OffsetDateTime
import java.util.*

/** 예약 Exposed DAO 엔티티 */
class ReservationEntity(
    id: EntityID<UUID>,
) : DateBaseEntity(id, ReservationTable) {

    companion object : UUIDEntityClass<ReservationEntity>(ReservationTable) {

        /** 예약 생성 팩토리 메서드. holdExpiresAt이 null이면 만료되지 않는다. 계약 개월 수와 담당자는 파트너 부킹만 넣는다 */
        fun create(
            memberId: UUID,
            stopId: UUID,
            slotNo: Short,
            consultationRequestedAt: OffsetDateTime,
            desiredContractStartDate: LocalDate,
            holdExpiresAt: OffsetDateTime?,
            stopName: String? = null,
            arsNo: String? = null,
            channel: BookingChannel = BookingChannel.MEMBER,
            agencyId: UUID? = null,
            bookingGroupId: UUID? = null,
            advertiserName: String? = null,
            requestMemo: String? = null,
            contractMonths: Int? = null,
            contactName: String? = null,
            contactPhone: String? = null,
            contactEmail: String? = null,
        ): ReservationEntity = new(UuidV7.generate()) {
            this.memberId = memberId
            this.stopId = stopId
            this.slotNo = slotNo
            this.status = ReservationStatus.PENDING
            this.holdExpiresAt = holdExpiresAt
            this.consultationRequestedAt = consultationRequestedAt
            this.desiredContractStartDate = desiredContractStartDate
            this.stopName = stopName
            this.arsNo = arsNo
            this.channel = channel
            this.agencyId = agencyId
            this.bookingGroupId = bookingGroupId
            this.advertiserName = advertiserName
            this.requestMemo = requestMemo
            this.contractMonths = contractMonths
            this.contactName = contactName
            this.contactPhone = contactPhone
            this.contactEmail = contactEmail
        }
    }

    var memberId by ReservationTable.memberId
        private set

    var stopId by ReservationTable.stopId
        private set

    var slotNo by ReservationTable.slotNo
        private set

    var status by ReservationTable.status
        private set

    var holdExpiresAt by ReservationTable.holdExpiresAt
        private set

    var consultationRequestedAt by ReservationTable.consultationRequestedAt
        private set

    var desiredContractStartDate by ReservationTable.desiredContractStartDate
        private set

    var assigneeId by ReservationTable.assigneeId
        private set

    var channel by ReservationTable.channel
        private set

    var agencyId by ReservationTable.agencyId
        private set

    var bookingGroupId by ReservationTable.bookingGroupId
        private set

    var advertiserName by ReservationTable.advertiserName
        private set

    var requestMemo by ReservationTable.requestMemo
        private set

    var stopName by ReservationTable.stopName
        private set

    var arsNo by ReservationTable.arsNo
        private set

    var confirmGroupId by ReservationTable.confirmGroupId
        private set

    var contractMonths by ReservationTable.contractMonths
        private set

    var contactName by ReservationTable.contactName
        private set

    var contactPhone by ReservationTable.contactPhone
        private set

    var contactEmail by ReservationTable.contactEmail
        private set

    val slot: SlotRef
        get() = SlotRef(stopId, slotNo)

    /** 선점 기간이 지났는지. 스케줄러가 아직 정리하지 못한 만료 선점을 예약 시점에 가려내는 데 쓴다. */
    fun isHoldExpired(now: OffsetDateTime): Boolean =
        status.holdsSlot && holdExpiresAt?.isBefore(now) == true

    /** [agencyId] 회사의 파트너 부킹인지. */
    fun isBookedBy(agencyId: UUID): Boolean = channel == BookingChannel.PARTNER && this.agencyId == agencyId

    /** 상태를 바꾼다. */
    fun changeStatus(
        target: ReservationStatus,
        holdExpiresAt: OffsetDateTime?,
        now: OffsetDateTime,
    ) {
        this.status = target
        this.holdExpiresAt = if (target.holdsSlot) holdExpiresAt else null
        this.updatedAt = now
    }

    /** 담당 관리자를 정한다. */
    fun assignTo(assigneeId: UUID) {
        this.assigneeId = assigneeId
    }

    /** 지금 속한 확정 그룹을 바꾼다(확정, 확정 정보 수정). 되돌려도 옛 그룹은 남는다 */
    fun moveToConfirmGroup(groupId: UUID, now: OffsetDateTime) {
        this.confirmGroupId = groupId
        this.updatedAt = now
    }

    /** 선점 만료 일시만 바꾼다(관리자 연장). */
    fun extendHold(holdExpiresAt: OffsetDateTime, now: OffsetDateTime) {
        this.holdExpiresAt = holdExpiresAt
        this.updatedAt = now
    }
}
