package com.media.bus.reservation.booking.entity.enums

import com.media.bus.common.entity.common.BaseEnum

/** 부킹 이력의 동작 */
enum class BookingAction(
    override val displayName: String,
) : BaseEnum {
    REQUESTED("신청"),
    APPROVED("승인"),
    REJECTED("반려"),
    CANCELLED("신청 취소"),
    EXTENDED("기한 연장"),
    APPROVAL_CANCELLED("확정 취소"),
    EXPIRED("기한 지남"),
    COMPLETED("계약 완료"),
    ;

    companion object {

        fun fromName(name: String): BookingAction? = BaseEnum.fromName<BookingAction>(name)
    }
}
