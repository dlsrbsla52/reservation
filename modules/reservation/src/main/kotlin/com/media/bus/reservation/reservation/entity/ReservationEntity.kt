package com.media.bus.reservation.reservation.entity

import com.media.bus.common.entity.common.DateBaseEntity
import com.media.bus.common.entity.common.UuidV7
import com.media.bus.reservation.reservation.entity.enums.BookingChannel
import com.media.bus.reservation.reservation.entity.enums.ReservationStatus
import com.media.bus.reservation.reservation.hold.SlotRef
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

        /** 예약 생성 팩토리 메서드. holdExpiresAt이 null이면 만료되지 않는다(파트너 부킹의 기본 유지 기간이 없을 때) */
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
        }
    }

    var memberId by ReservationTable.memberId
    var stopId by ReservationTable.stopId
    var slotNo by ReservationTable.slotNo

    var status by ReservationTable.status
        private set

    var holdExpiresAt by ReservationTable.holdExpiresAt
        private set

    var consultationRequestedAt by ReservationTable.consultationRequestedAt
    var desiredContractStartDate by ReservationTable.desiredContractStartDate
    var assigneeId by ReservationTable.assigneeId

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

    var approvalGroupId by ReservationTable.approvalGroupId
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

    /** 지금 속한 승인 그룹을 바꾼다(가부킹 승인, 승인 정보 수정). */
    fun moveToApprovalGroup(groupId: UUID, now: OffsetDateTime) {
        this.approvalGroupId = groupId
        this.updatedAt = now
    }

    /** 선점 만료 일시만 바꾼다(관리자 연장). */
    fun extendHold(holdExpiresAt: OffsetDateTime, now: OffsetDateTime) {
        this.holdExpiresAt = holdExpiresAt
        this.updatedAt = now
    }
}
