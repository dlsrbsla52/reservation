package com.media.bus.reservation.booking.lock

import java.util.*

/** 잠금 행의 키. 같은 대상을 잠그는 코드는 모두 이 함수로 키를 만든다 */
object BookingLockKey {

    fun slot(stopId: UUID, slotNo: Short): String = "slot:$stopId:$slotNo"

    fun agency(agencyId: UUID): String = "agency:$agencyId"

    fun member(memberId: UUID): String = "member:$memberId"
}
