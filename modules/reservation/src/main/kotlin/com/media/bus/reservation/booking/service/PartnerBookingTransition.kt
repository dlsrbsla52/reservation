package com.media.bus.reservation.booking.service

import com.media.bus.common.exceptions.BusinessException
import com.media.bus.reservation.booking.entity.ReservationHistoryEntity
import com.media.bus.reservation.booking.entity.enums.BookingAction
import com.media.bus.reservation.booking.entity.enums.BookingActorType
import com.media.bus.reservation.reservation.entity.ReservationEntity
import java.time.OffsetDateTime
import java.util.*

/** 파트너 부킹의 상태 전이. 모든 동작이 이 함수 하나를 거친다. 행 잠금과 트랜잭션은 부르는 쪽이 맡는다 */
object PartnerBookingTransition {

    /** 받는 상태 확인 → [guard] → 상태 변경 → 이력 저장 순서로 적용한다. [holdExpiresAt]의 null은 만료 없음이라 기한을 바꾸지 않는 동작도 지금 값을 넘긴다 */
    fun apply(
        booking: ReservationEntity,
        action: BookingAction,
        actorType: BookingActorType,
        actorId: UUID?,
        now: OffsetDateTime,
        holdExpiresAt: OffsetDateTime?,
        reason: String? = null,
        guard: () -> Unit = {},
    ) {
        val fromStatus = booking.status

        if (fromStatus !in action.from) throw BusinessException(action.rejection)

        guard()
        val toStatus = action.statusAfter(fromStatus)
        booking.changeStatus(toStatus, holdExpiresAt, now)
        ReservationHistoryEntity.create(
            reservation = booking,
            action = action,
            fromStatus = fromStatus,
            toStatus = toStatus,
            actorType = actorType,
            actorId = actorId,
            reason = reason,
            holdExpiresAt = booking.holdExpiresAt,
        )
    }
}
