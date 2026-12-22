package com.media.bus.reservation.booking.lock

import com.media.bus.reservation.support.SQLSTATE_UNIQUE_VIOLATION
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component
import java.sql.SQLException

/** 본 트랜잭션보다 먼저 잠금 행을 만들어 두는 도우미. 트랜잭션 밖에서만 부른다 */
@Component
class BookingLockPreparer(
    private val bookingLockRepository: BookingLockRepository,
) {

    private val log = LoggerFactory.getLogger(javaClass)

    /** 키마다 행을 만든다. 다른 요청이 먼저 만든 유니크 위반(23505)만 무시한다 */
    fun prepare(vararg keys: String) {
        keys.forEach { key ->
            try {
                bookingLockRepository.ensure(key)
            } catch (e: SQLException) {
                if (e.sqlState != SQLSTATE_UNIQUE_VIOLATION) throw e

                log.debug("[BookingLockPreparer] 다른 요청이 먼저 잠금 행을 만듦: key={}", key)
            }
        }
    }
}
