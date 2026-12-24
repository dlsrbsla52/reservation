package com.media.bus.reservation.reservation.service

import com.media.bus.reservation.booking.entity.enums.BookingAction
import com.media.bus.reservation.booking.entity.enums.BookingActorType
import com.media.bus.reservation.booking.service.PartnerBookingTransition
import com.media.bus.reservation.reservation.entity.ReservationConsultationEntity
import com.media.bus.reservation.reservation.entity.ReservationEntity
import com.media.bus.reservation.reservation.entity.enums.BookingChannel
import com.media.bus.reservation.reservation.entity.enums.ReservationStatus
import org.slf4j.LoggerFactory
import java.time.OffsetDateTime

/** 만료 시각이 지난 예약·부킹을 끝낸다. 이력은 넘겨받는 쪽이 아니라 만료되는 쪽의 경로로 남긴다 */
object HoldExpiry {

    private const val MEMBER_EXPIRY_NOTE = "선점 기간 만료"

    private val log = LoggerFactory.getLogger(javaClass)

    /** 회원 예약은 상담 이력에, 파트너 부킹은 부킹 이력에 시스템이 한 일로 남긴다. 행 잠금과 트랜잭션은 부르는 쪽이 맡는다 */
    fun expire(holder: ReservationEntity, now: OffsetDateTime) {
        when (holder.channel) {
            BookingChannel.MEMBER -> {
                holder.changeStatus(ReservationStatus.EXPIRED, holdExpiresAt = null, now = now)
                ReservationConsultationEntity.create(holder, ReservationStatus.EXPIRED, MEMBER_EXPIRY_NOTE)
            }

            BookingChannel.PARTNER ->
                PartnerBookingTransition.apply(holder, BookingAction.EXPIRED, BookingActorType.SYSTEM, null, now, holder.holdExpiresAt)
        }
    }

    /** 잠근 선점자가 아직 유효하면 그대로 돌려준다. 만료됐으면 끝내고 바로 DB로 내보내 광고면을 비운 뒤 null을 돌려준다 */
    fun clearIfExpired(holder: ReservationEntity, now: OffsetDateTime): ReservationEntity? {
        if (!holder.isHoldExpired(now)) return holder

        expire(holder, now)
        holder.flush()
        log.info("[HoldExpiry] 만료된 선점 정리: reservationId={}, stopId={}, slotNo={}", holder.id.value, holder.stopId, holder.slotNo)

        return null
    }
}
