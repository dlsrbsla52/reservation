package com.media.bus.app.support

import io.github.resilience4j.bulkhead.BulkheadRegistry
import org.assertj.core.api.Assertions.assertThat
import java.time.Duration
import java.util.concurrent.atomic.AtomicInteger

private const val POLL_MILLIS = 10L
private val STATE_WAIT: Duration = Duration.ofSeconds(10)

/** 만든 뒤로 벌크헤드에 들어간 호출과 거절된 호출을 센다. 기다리는 호출은 어느 쪽에도 들지 않는다 */
class BulkheadProbe(
    registry: BulkheadRegistry,
    name: String,
) {

    private val bulkhead = registry.find(name).orElseThrow()
    private val permittedCalls = AtomicInteger()
    private val rejectedCalls = AtomicInteger()

    init {
        bulkhead.eventPublisher
            .onCallPermitted { permittedCalls.incrementAndGet() }
            .onCallRejected { rejectedCalls.incrementAndGet() }
    }

    val decided: Int get() = permittedCalls.get() + rejectedCalls.get()

    val permitted: Int get() = permittedCalls.get()

    val full: Boolean get() = bulkhead.metrics.availableConcurrentCalls == 0

    val idle: Boolean get() = bulkhead.metrics.availableConcurrentCalls == bulkhead.metrics.maxAllowedConcurrentCalls

    override fun toString(): String =
        "허용 ${permittedCalls.get()}, 거절 ${rejectedCalls.get()}, 남은 자리 ${bulkhead.metrics.availableConcurrentCalls}"
}

/** 테스트가 뜻하는 상태가 될 때까지 기다린다. 10초 안에 되지 않으면 경합이 만들어지지 않은 것이므로 실패한다 */
fun awaitState(
    state: String,
    vararg probes: BulkheadProbe,
    reached: () -> Boolean,
) {
    val deadline = System.nanoTime() + STATE_WAIT.toNanos()
    var done = reached()

    while (!done && System.nanoTime() < deadline) {
        Thread.sleep(POLL_MILLIS)
        done = reached()
    }

    assertThat(done).describedAs("%s (%s)", state, probes.toList()).isTrue()
}
