package com.media.bus.reservation.support

import com.media.bus.common.exceptions.BusinessException
import com.media.bus.common.result.Result
import com.media.bus.reservation.booking.dto.PartnerBookingItem
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import java.time.OffsetDateTime
import java.util.*
import java.util.concurrent.Callable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.Result as Outcome

/** 정류장 하나의 신청이 [expected] 코드로 실패했고 부킹 정보가 없는지 확인한다 */
fun PartnerBookingItem.assertFailed(expected: Result) {
    assertThat(errorCode).isEqualTo(expected.code)
    assertThat(success).isFalse()
    assertThat(message).isNotNull()
    assertThat(bookingId).isNull()
    assertThat(holdExpiresAt).isNull()
}

/** 정류장 하나의 신청이 성공했고 오류 정보가 없는지 확인한다 */
fun PartnerBookingItem.assertBooked() {
    assertThat(errorCode).isNull()
    assertThat(success).isTrue()
    assertThat(message).isNull()
    assertThat(bookingId).isNotNull()
    assertThat(holdExpiresAt).isNotNull()
}

/** [block]이 [expected] 코드의 비즈니스 예외로 끝나는지 확인한다 */
fun assertRejected(expected: Result, block: () -> Unit) {
    assertThatThrownBy(block)
        .isInstanceOf(BusinessException::class.java)
        .extracting("result")
        .isEqualTo(expected)
}

/** [block]이 [expected] 코드로 거절되고, 부킹과 이력을 하나도 바꾸지 않는지 확인한다 */
fun BookingTestEnv.assertRejectedWithoutChange(
    bookingId: UUID,
    expected: Result,
    block: () -> Unit,
) {
    val savedBefore = saved(bookingId)
    val historyBefore = historyOf(bookingId)

    assertRejected(expected, block)

    assertThat(saved(bookingId)).isEqualTo(savedBefore)
    assertThat(historyOf(bookingId)).isEqualTo(historyBefore)
}

/** 만료 일시가 [from]과 [to] 사이에 정해진 7일 뒤인지 확인한다 */
fun assertSevenDaysLater(
    actual: OffsetDateTime?,
    from: OffsetDateTime,
    to: OffsetDateTime,
) {
    assertThat(checkNotNull(actual).toInstant())
        .isBetween(from.plusDays(7).minusSeconds(1).toInstant(), to.plusDays(7).plusSeconds(1).toInstant())
}

/** 모든 작업을 같은 순간에 출발시키고 결과를 순서대로 모은다. 제한 시간 안에 끝나지 않으면 실패한다 */
fun <T> race(tasks: List<() -> T>): List<Outcome<T>> {
    val pool = Executors.newFixedThreadPool(tasks.size)
    val ready = CountDownLatch(tasks.size)
    val start = CountDownLatch(1)

    try {
        val futures = tasks.map { task ->
            pool.submit(
                Callable {
                    ready.countDown()
                    start.await()
                    runCatching(task)
                },
            )
        }
        check(ready.await(10, TimeUnit.SECONDS)) { "모든 작업이 출발선에 서지 못했다" }
        start.countDown()

        return futures.map { it.get(40, TimeUnit.SECONDS) }
    } finally {
        pool.shutdownNow()
    }
}
