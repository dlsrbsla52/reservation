package com.media.bus.reservation.slot

import com.media.bus.common.exceptions.BusinessException
import com.media.bus.reservation.reservation.entity.ReservationEntity
import com.media.bus.reservation.reservation.result.ReservationResult
import java.time.OffsetDateTime
import java.util.*

/** 만료된 선점을 되살릴 때의 한도 확인. 회원 예약과 파트너 부킹이 같이 쓴다 */
object HoldRevivalLimit {

    /** 행을 잠근 [holder]가 [now]에 만료됐을 때만 본다. [lockedOwnerId]는 행보다 먼저 잠근 회원이나 거래처이고 잠그지 못했으면 null이다. null이면 R0014, 세어 보니 [limit] 이상이면 R0009다 */
    fun check(
        holder: ReservationEntity,
        now: OffsetDateTime,
        lockedOwnerId: UUID?,
        limit: Int,
        countActive: (UUID, OffsetDateTime) -> Long,
    ) {
        if (!holder.isHoldExpired(now)) return

        val ownerId = lockedOwnerId ?: throw BusinessException(ReservationResult.RESERVATION_IN_PROGRESS)

        if (countActive(ownerId, now) >= limit) throw BusinessException(ReservationResult.RESERVATION_LIMIT_EXCEEDED)
    }
}
