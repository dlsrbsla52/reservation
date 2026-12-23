package com.media.bus.reservation.booking.lock

import com.media.bus.common.exceptions.ServiceException
import com.media.bus.common.result.type.CommonResult
import com.media.bus.reservation.booking.entity.BookingLockTable
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.vendors.ForUpdateOption
import org.jetbrains.exposed.v1.jdbc.Query
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Repository
import org.springframework.transaction.annotation.Propagation
import org.springframework.transaction.annotation.Transactional

/** 잠금 행 저장소 */
@Repository
class BookingLockRepository {

    private val log = LoggerFactory.getLogger(javaClass)

    /** 행이 없으면 만든다. 짧은 트랜잭션 하나로 끝나고, 다른 요청이 먼저 만들었으면 유니크 위반이 그대로 나온다 */
    @Transactional
    fun ensure(key: String) {
        if (rowOf(key).any()) return

        BookingLockTable.insert { it[lockKey] = key }
    }

    /** 트랜잭션이 끝날 때까지 행을 잠근다. 다른 트랜잭션이 잡고 있으면 기다리고, 행이 없으면 예외로 멈춘다 */
    @Transactional(propagation = Propagation.MANDATORY)
    fun lock(key: String) {
        if (rowOf(key).forUpdate().toList().size != 1) {
            log.error("[BookingLockRepository] 잠금 행이 없어 잠그지 못함: key={}", key)
            throw ServiceException(CommonResult.ERROR)
        }
    }

    /** 기다리지 않고 행을 잠근다. 이미 잠겨 있거나 행이 없으면 false다 */
    @Transactional(propagation = Propagation.MANDATORY)
    fun tryLock(key: String): Boolean =
        rowOf(key).forUpdate(ForUpdateOption.PostgreSQL.ForUpdate(ForUpdateOption.PostgreSQL.MODE.SKIP_LOCKED)).toList().size == 1

    private fun rowOf(key: String): Query = BookingLockTable.selectAll().where { BookingLockTable.lockKey eq key }
}
