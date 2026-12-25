package com.media.bus.common.persistence

import org.springframework.dao.DataAccessResourceFailureException
import org.springframework.dao.QueryTimeoutException
import java.sql.SQLException
import java.sql.SQLTransientConnectionException
import java.util.*

/** SQLState 앞 두 자리가 `08`이면 연결 오류다. */
private const val CONNECTION_EXCEPTION_CLASS = "08"

/** PostgreSQL이 내려가는 중이거나 아직 뜨지 않은 상태(admin_shutdown, crash_shutdown, cannot_connect_now) */
private val SHUTDOWN_STATES = setOf("57P01", "57P02", "57P03")

/**
 * 저장소(DB·Valkey)에 연결하지 못해 난 오류인지 판정한다.
 *
 * Exposed와 트랜잭션 관리자는 연결 실패를 자기 예외로 감싸므로 원인 사슬을 끝까지 본다. 원인이 순환하면 이미 본 예외에서 멈춘다.
 * 제약 위반이나 문법 오류처럼 다시 시도해도 같은 오류는 false다.
 */
fun isStoreUnavailable(error: Throwable): Boolean {
    val visited = Collections.newSetFromMap(IdentityHashMap<Throwable, Boolean>())

    return generateSequence(error) { it.cause }.takeWhile { visited.add(it) }.any(::isConnectionFailure)
}

private fun isConnectionFailure(error: Throwable): Boolean = when (error) {
    is SQLTransientConnectionException, is DataAccessResourceFailureException, is QueryTimeoutException -> true
    is SQLException -> isConnectionState(error.sqlState.orEmpty())
    else -> false
}

private fun isConnectionState(sqlState: String): Boolean = sqlState.startsWith(CONNECTION_EXCEPTION_CLASS) || sqlState in SHUTDOWN_STATES
