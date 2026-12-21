package com.media.bus.reservation.booking.entity.enums

import com.media.bus.common.entity.common.BaseEnum

/** 부킹을 처리한 쪽 */
enum class BookingActorType(
    override val displayName: String,
) : BaseEnum {
    PARTNER("파트너"),
    ADMIN("관리자"),
    SYSTEM("시스템"),
    ;

    companion object {

        fun fromName(name: String): BookingActorType? = BaseEnum.fromName<BookingActorType>(name)
    }
}
