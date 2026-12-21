package com.media.bus.reservation.booking.lock

/** 본 트랜잭션보다 먼저 잠금 행을 만들어 두는 도우미. 트랜잭션 밖에서만 부른다 */
class BookingLockPreparer(
    private val bookingLockRepository: BookingLockRepository,
) {

    /** 키마다 행을 만든다. 다른 요청이 먼저 만든 유니크 위반(23505)만 무시한다 */
    fun prepare(vararg keys: String): Unit = TODO()
}
