package com.media.bus.reservation.reservation.entity.enums

import com.media.bus.common.entity.common.BaseEnum

/** 예약이 들어온 경로 */
enum class BookingChannel(
    override val displayName: String,
) : BaseEnum {
    MEMBER("회원 예약"),
    PARTNER("파트너 부킹"),
    ;

    companion object {

        fun fromName(name: String): BookingChannel? = BaseEnum.fromName<BookingChannel>(name)
    }
}
