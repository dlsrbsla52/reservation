package com.media.bus.reservation.booking.entity.enums

import com.media.bus.common.entity.common.BaseEnum
import com.media.bus.reservation.reservation.entity.enums.ReservationStatus
import com.media.bus.reservation.reservation.result.ReservationResult

/** 부킹 이력의 동작. 받는 상태(from), 바뀐 뒤 상태(to, null이면 상태를 그대로 둔다), 상태가 맞지 않을 때의 코드(rejection)를 함께 둔다 */
enum class BookingAction(
    override val displayName: String,
    val from: Set<ReservationStatus>,
    val to: ReservationStatus?,
    val rejection: ReservationResult,
) : BaseEnum {
    REQUESTED("가부킹 신청", emptySet(), ReservationStatus.PENDING, ReservationResult.RESERVATION_INVALID_STATE_TRANSITION),
    APPROVED("가부킹 완료", setOf(ReservationStatus.PENDING), ReservationStatus.APPROVED, ReservationResult.RESERVATION_INVALID_STATE_TRANSITION),
    REJECTED("반려", setOf(ReservationStatus.PENDING), ReservationStatus.REJECTED, ReservationResult.RESERVATION_INVALID_STATE_TRANSITION),
    CANCELLED("신청 취소", setOf(ReservationStatus.PENDING), ReservationStatus.CANCELLED, ReservationResult.RESERVATION_NOT_CANCELLABLE),
    HOLD_CHANGED(
        "기한 변경",
        setOf(ReservationStatus.PENDING, ReservationStatus.APPROVED),
        null,
        ReservationResult.RESERVATION_INVALID_STATE_TRANSITION,
    ),
    APPROVAL_CANCELLED(
        "가부킹 취소",
        setOf(ReservationStatus.APPROVED),
        ReservationStatus.REJECTED,
        ReservationResult.RESERVATION_INVALID_STATE_TRANSITION,
    ),
    CONFIRMED("확정", setOf(ReservationStatus.APPROVED), ReservationStatus.CONFIRMED, ReservationResult.RESERVATION_INVALID_STATE_TRANSITION),
    CONFIRM_UPDATED("확정 정보 수정", setOf(ReservationStatus.CONFIRMED), null, ReservationResult.RESERVATION_INVALID_STATE_TRANSITION),
    CONFIRM_REVERTED(
        "확정 되돌리기",
        setOf(ReservationStatus.CONFIRMED),
        ReservationStatus.APPROVED,
        ReservationResult.RESERVATION_INVALID_STATE_TRANSITION,
    ),
    EXPIRED(
        "기한 지남",
        setOf(ReservationStatus.PENDING, ReservationStatus.APPROVED),
        ReservationStatus.EXPIRED,
        ReservationResult.RESERVATION_INVALID_STATE_TRANSITION,
    ),
    COMPLETED("계약 완료", emptySet(), ReservationStatus.COMPLETED, ReservationResult.RESERVATION_INVALID_STATE_TRANSITION),
    ;

    /** [from] 상태에서 이 동작을 적용한 뒤의 상태 */
    fun statusAfter(from: ReservationStatus): ReservationStatus = to ?: from

    companion object {

        fun fromName(name: String): BookingAction? = BaseEnum.fromName<BookingAction>(name)
    }
}
