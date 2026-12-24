package com.media.bus.reservation.reservation.entity.enums

import com.media.bus.common.entity.common.BaseEnum

/** 예약 상태 Enum */
@Suppress("unused")
enum class ReservationStatus(
    override val displayName: String,
) : BaseEnum {
    PENDING("상담 대기"),
    CONSULTING("상담 중"),
    APPROVED("가부킹 완료"),
    CONFIRMED("확정"),
    COMPLETED("상담 완료"),
    CANCELLED("취소됨"),
    REJECTED("반려됨"),
    EXPIRED("기간 만료"),
    ;

    val holdsSlot: Boolean
        get() = this == PENDING || this == CONSULTING || this == APPROVED || this == CONFIRMED

    /** 회원 예약이 현재 상태에서 `target` 상태로 바뀔 수 있는지. 파트너 부킹의 전이는 `BookingAction`이 정한다 */
    fun canTransitionTo(target: ReservationStatus): Boolean = when (this) {
        PENDING -> target == CONSULTING || target == CANCELLED || target == REJECTED || target == EXPIRED
        CONSULTING -> target == COMPLETED || target == REJECTED || target == EXPIRED
        APPROVED, CONFIRMED, COMPLETED, CANCELLED, REJECTED, EXPIRED -> false
    }

    companion object {

        val HOLDING: List<ReservationStatus> = entries.filter { it.holdsSlot }

        fun fromName(name: String): ReservationStatus? = BaseEnum.fromName<ReservationStatus>(name)
    }
}
