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

    /** 현재 상태에서 `target` 상태로 전이 가능한지 검사한다. */
    fun canTransitionTo(target: ReservationStatus, channel: BookingChannel = BookingChannel.MEMBER): Boolean = when (channel) {
        BookingChannel.MEMBER -> canMemberTransitionTo(target)
        BookingChannel.PARTNER -> canPartnerTransitionTo(target)
    }

    private fun canPartnerTransitionTo(target: ReservationStatus): Boolean = when (this) {
        PENDING -> target == APPROVED || target == REJECTED || target == CANCELLED || target == EXPIRED
        APPROVED -> target == CONFIRMED || target == REJECTED || target == EXPIRED
        CONFIRMED -> target == APPROVED
        CONSULTING, COMPLETED, CANCELLED, REJECTED, EXPIRED -> false
    }

    private fun canMemberTransitionTo(target: ReservationStatus): Boolean = when (this) {
        PENDING -> target == CONSULTING || target == CANCELLED || target == REJECTED || target == EXPIRED
        CONSULTING -> target == COMPLETED || target == REJECTED || target == EXPIRED
        APPROVED, CONFIRMED, COMPLETED, CANCELLED, REJECTED, EXPIRED -> false
    }

    companion object {

        val HOLDING: List<ReservationStatus> = entries.filter { it.holdsSlot }

        fun fromName(name: String): ReservationStatus? = BaseEnum.fromName<ReservationStatus>(name)
    }
}
