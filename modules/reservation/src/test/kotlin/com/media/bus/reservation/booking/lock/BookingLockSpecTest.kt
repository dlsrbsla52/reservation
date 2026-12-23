package com.media.bus.reservation.booking.lock

import com.media.bus.common.exceptions.ServiceException
import com.media.bus.common.result.type.CommonResult
import com.media.bus.reservation.support.BookingTestEnv
import io.mockk.every
import io.mockk.mockk
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import java.sql.SQLException
import java.util.*

/** 잠금 행 규칙. 다른 트랜잭션과 겹치는 경우는 PartnerBookingPostgresIT가 본다 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@DisplayName("잠금 행")
class BookingLockSpecTest {

    private val env = BookingTestEnv.h2()

    @AfterAll
    fun tearDown() = env.close()

    private fun newKey(): String = BookingLockKey.slot(UUID.randomUUID(), 1)

    @Test
    fun `행이 없는 키를 잠그면 오류로 멈춘다`() {
        assertThatThrownBy { env.tx { env.locks.lock(newKey()) } }
            .isInstanceOf(ServiceException::class.java)
            .extracting("result")
            .isEqualTo(CommonResult.ERROR)
    }

    @Test
    fun `기다리지 않는 잠금은 행이 없으면 false고 있으면 true다`() {
        val key = newKey()
        val missing = env.tx { env.locks.tryLock(key) }

        env.lockPreparer.prepare(key)

        assertThat(missing).isFalse()
        assertThat(env.tx { env.locks.tryLock(key) }).isTrue()
    }

    @Test
    fun `준비한 키는 잠글 수 있고 여러 번 준비해도 한 줄이다`() {
        val first = newKey()
        val second = newKey()

        env.lockPreparer.prepare(first)
        env.lockPreparer.prepare(first, second)
        env.tx {
            env.locks.lock(first)
            env.locks.lock(second)
        }

        assertThat(env.lockRowCount(first)).isEqualTo(1)
        assertThat(env.lockRowCount(second)).isEqualTo(1)
    }

    @Test
    fun `행을 만들다 유니크 위반이 아닌 오류가 나면 무시하지 않는다`() {
        val failing = mockk<BookingLockRepository>()
        every { failing.ensure(any()) } throws SQLException("연결 끊김", "08006")

        assertThatThrownBy { BookingLockPreparer(failing).prepare(newKey()) }
            .satisfies({ thrown -> assertThat(generateSequence(thrown) { it.cause }.any { it is SQLException }).isTrue() })
    }
}
