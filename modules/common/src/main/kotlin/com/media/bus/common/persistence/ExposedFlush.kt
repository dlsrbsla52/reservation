package com.media.bus.common.persistence

import com.media.bus.common.exceptions.BusinessException
import org.jetbrains.exposed.v1.dao.flushCache
import org.jetbrains.exposed.v1.exceptions.ExposedSQLException
import org.jetbrains.exposed.v1.jdbc.transactions.TransactionManager

/** 유니크 제약 위반 */
const val SQLSTATE_UNIQUE_VIOLATION = "23505"

/** 배타 제약(EXCLUDE) 위반 */
const val SQLSTATE_EXCLUSION_VIOLATION = "23P01"

/**
 * [block]에서 난 DB 오류 중 [sqlState]인 것만 [onViolation]의 업무 예외로 바꾼다. 다른 오류는 같은 객체를 그대로 던진다.
 *
 * PostgreSQL은 제약 위반 뒤 트랜잭션을 중단시킨다. 바꾼 예외를 잡아 같은 트랜잭션에서 쿼리를 이어 가면 안 된다.
 */
inline fun <T> translating(
    sqlState: String,
    onViolation: (ExposedSQLException) -> BusinessException,
    block: () -> T,
): T = try {
    block()
} catch (e: ExposedSQLException) {
    throw if (e.sqlState == sqlState) onViolation(e) else e
}

/**
 * 현재 트랜잭션에 쌓인 DAO 변경을 지금 DB로 내보내고, [sqlState] 위반만 [onViolation]의 업무 예외로 바꾼다.
 *
 * Exposed DAO는 쓰기를 커밋까지 미루므로, 서비스 안에서 위반을 알아내려면 먼저 내보내야 한다.
 */
fun flushTranslating(sqlState: String, onViolation: (ExposedSQLException) -> BusinessException) {
    translating(sqlState, onViolation) { TransactionManager.current().flushCache() }
}
