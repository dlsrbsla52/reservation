package com.media.bus.reservation.booking.lock

import org.springframework.stereotype.Repository

/** 잠금 행 저장소 */
@Repository
class BookingLockRepository {

    /** 행이 없으면 만든다. 짧은 트랜잭션 하나로 끝나고, 다른 요청이 먼저 만들었으면 유니크 위반이 그대로 나온다 */
    fun ensure(key: String): Unit = TODO()

    /** 트랜잭션이 끝날 때까지 행을 잠근다. 다른 트랜잭션이 잡고 있으면 기다리고, 행이 없으면 예외로 멈춘다 */
    fun lock(key: String): Unit = TODO()

    /** 기다리지 않고 행을 잠근다. 이미 잠겨 있거나 행이 없으면 false다 */
    fun tryLock(key: String): Boolean = TODO()
}
