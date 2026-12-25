package com.media.bus.common.persistence

import io.mockk.mockk
import org.assertj.core.api.Assertions.assertThat
import org.jetbrains.exposed.v1.core.Transaction
import org.jetbrains.exposed.v1.exceptions.ExposedSQLException
import org.junit.jupiter.api.Assertions.assertTimeoutPreemptively
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import org.springframework.dao.DataAccessResourceFailureException
import org.springframework.dao.QueryTimeoutException
import org.springframework.transaction.TransactionSystemException
import java.sql.SQLException
import java.sql.SQLTransientConnectionException
import java.time.Duration

/**
 * ## 저장소 연결 장애 판정
 *
 * 연결 장애(잠시 후 다시 시도)와 쿼리·데이터 잘못(서버 오류)을 가른다.
 */
@DisplayName("isStoreUnavailable — 저장소 장애 판정")
class StoreUnavailableSpecTest {

    @Test
    fun `연결 실패와 저장소 접근 실패와 시간 초과 예외는 저장소 장애다`() {
        val failures = listOf(
            SQLTransientConnectionException("dummy"),
            DataAccessResourceFailureException("dummy"),
            QueryTimeoutException("dummy"),
        )

        assertThat(failures).allMatch { isStoreUnavailable(it) }
    }

    @Test
    fun `원인 사슬 안쪽에 있어도 저장소 장애다`() {
        val failures = listOf(
            SQLTransientConnectionException("dummy"),
            DataAccessResourceFailureException("dummy"),
            QueryTimeoutException("dummy"),
            SQLException("dummy", "08006"),
        )

        assertThat(failures).allMatch { isStoreUnavailable(IllegalStateException(RuntimeException(it))) }
    }

    @ParameterizedTest
    @ValueSource(strings = ["08000", "08001", "08003", "08006", "57P01", "57P02", "57P03"])
    fun `연결이 끊겼거나 DB가 내려가는 중인 SQLState는 저장소 장애다`(sqlState: String) {
        val failure = SQLException("dummy", sqlState)

        assertThat(isStoreUnavailable(failure)).isTrue()
        assertThat(isStoreUnavailable(exposedFailure(failure))).isTrue()
        assertThat(isStoreUnavailable(TransactionSystemException("dummy", failure))).isTrue()
    }

    @ParameterizedTest
    @ValueSource(strings = ["23505", "42P01"])
    fun `제약 위반과 없는 테이블은 저장소 장애가 아니다`(sqlState: String) {
        val failure = SQLException("dummy", sqlState)

        assertThat(isStoreUnavailable(failure)).isFalse()
        assertThat(isStoreUnavailable(exposedFailure(failure))).isFalse()
    }

    @Test
    fun `SQLState가 없는 SQLException과 SQL과 무관한 예외는 저장소 장애가 아니다`() {
        val failures = listOf(SQLException("dummy"), IllegalStateException("dummy"), RuntimeException(IllegalArgumentException("dummy")))

        assertThat(failures).noneMatch { isStoreUnavailable(it) }
    }

    @Test
    fun `원인이 순환해도 판정이 끝난다`() {
        val inner = IllegalStateException()
        val outer = RuntimeException(inner)
        inner.initCause(outer)

        val unavailable = assertTimeoutPreemptively<Boolean>(Duration.ofSeconds(5)) { isStoreUnavailable(outer) }

        assertThat(unavailable).isFalse()
    }

    private fun exposedFailure(cause: SQLException): ExposedSQLException =
        ExposedSQLException(cause, emptyList(), mockk<Transaction>())
}
