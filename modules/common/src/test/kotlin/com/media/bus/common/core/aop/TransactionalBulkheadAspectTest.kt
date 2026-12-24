package com.media.bus.common.core.aop

import io.github.resilience4j.bulkhead.Bulkhead
import io.github.resilience4j.bulkhead.BulkheadFullException
import io.github.resilience4j.bulkhead.BulkheadRegistry
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.ObjectProvider
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.EnableAspectJAutoProxy
import org.springframework.stereotype.Repository
import org.springframework.test.context.TestPropertySource
import org.springframework.transaction.annotation.Transactional
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.atomic.AtomicInteger

@SpringBootTest(
    properties = [
        // Exposed 0.61.0 starter가 Spring Boot 3.x 구 패키지(autoconfigure.jdbc)를 참조하여
        // Spring Boot 4.x에서 ClassNotFoundException 발생 → ExposedAutoConfiguration 제외
        "spring.autoconfigure.exclude=org.jetbrains.exposed.v1.spring.boot4.autoconfigure.ExposedAutoConfiguration",
    ],
)
@TestPropertySource(
    properties = [
        "hig.bulkhead.database-name=orderDatabase",
        "resilience4j.bulkhead.instances.orderDatabase.maxConcurrentCalls=5",
        "resilience4j.bulkhead.instances.orderDatabase.maxWaitDuration=100ms",
        "spring.datasource.url=jdbc:h2:mem:testdb;DB_CLOSE_DELAY=-1;DB_CLOSE_ON_EXIT=FALSE",
        "spring.datasource.driver-class-name=org.h2.Driver",
        "spring.datasource.username=sa",
        "spring.datasource.password=",
        "spring.liquibase.enabled=false",
    ],
)
class TransactionalBulkheadAspectTest {

    @Autowired
    private lateinit var testService: TestService

    @Autowired
    private lateinit var repositoryProbe: RepositoryProbe

    @Autowired
    private lateinit var transactionalClassProbe: TransactionalClassProbe

    @Autowired
    private lateinit var bulkheadRegistry: BulkheadRegistry

    private lateinit var bulkhead: Bulkhead

    @BeforeEach
    fun setUp() {
        bulkhead = bulkheadRegistry.bulkhead("orderDatabase")
    }

    @Test
    fun `Bulkhead 허용량을 초과하는 동시 요청은 차단되어야 한다`() {
        val maxCalls = 5
        val totalTaskCount = 10

        val latch = CountDownLatch(1)
        val futures = mutableListOf<Future<String>>()
        val successCount = AtomicInteger()
        val rejectionCount = AtomicInteger()

        // Virtual Thread Executor 사용
        Executors.newVirtualThreadPerTaskExecutor().use { executor ->
            for (i in 0 until totalTaskCount) {
                futures.add(
                    executor.submit<String> {
                        try {
                            latch.await() // 시작 신호 대기
                            testService.longRunningTransaction()
                        } catch (e: BulkheadFullException) {
                            rejectionCount.incrementAndGet()
                            throw e
                        } catch (_: Exception) {
                            "Error"
                        }
                    },
                )
            }

            latch.countDown() // 동시 시작
        }
        // try-with-resources 구문에 의해 모든 태스크가 끝날 때까지 여기서 대기

        // 결과 검증
        for (future in futures) {
            try {
                val result = future.get()

                if ("Success" == result) {
                    successCount.incrementAndGet()
                }
            } catch (_: ExecutionException) {
                // BulkheadFullException은 여기서 잡힘
            }
        }

        assertThat(successCount.get()).isEqualTo(maxCalls)
        assertThat(rejectionCount.get()).isGreaterThan(0)

        // 퍼밋이 정상 반환되었는지 확인
        assertThat(bulkhead.metrics.availableConcurrentCalls).isEqualTo(maxCalls)
    }

    @Test
    fun `동일 스레드 내 중첩 트랜잭션 호출 시 퍼밋을 추가 점유하지 않아야 한다`() {
        val initialPermits = bulkhead.metrics.availableConcurrentCalls

        val remaining = testService.outerTransaction()

        // 바깥 호출이 퍼밋 하나를 쓰고, 안쪽 호출이 실행되는 동안에도 남은 수가 그대로여야 한다.
        assertThat(remaining.outer).isEqualTo(initialPermits - 1)
        assertThat(remaining.inner).isEqualTo(initialPermits - 1)
        assertThat(bulkhead.metrics.availableConcurrentCalls).isEqualTo(initialPermits)
    }

    @Test
    fun `@Repository 빈의 메서드는 실행되는 동안 퍼밋 하나를 쓴다`() {
        val initialPermits = bulkhead.metrics.availableConcurrentCalls

        assertThat(repositoryProbe.remainingPermits()).isEqualTo(initialPermits - 1)
        assertThat(bulkhead.metrics.availableConcurrentCalls).isEqualTo(initialPermits)
    }

    @Test
    fun `클래스에 @Transactional을 단 빈의 메서드는 실행되는 동안 퍼밋 하나를 쓴다`() {
        val initialPermits = bulkhead.metrics.availableConcurrentCalls

        assertThat(transactionalClassProbe.remainingPermits()).isEqualTo(initialPermits - 1)
        assertThat(bulkhead.metrics.availableConcurrentCalls).isEqualTo(initialPermits)
    }

    @Test
    fun `비즈니스 예외 발생 시에도 퍼밋은 정상 반납되어야 한다`() {
        val initialPermits = bulkhead.metrics.availableConcurrentCalls
        assertThrows(RuntimeException::class.java) { testService.exceptionTransaction() }
        assertThat(bulkhead.metrics.availableConcurrentCalls).isEqualTo(initialPermits)
    }

    @TestConfiguration
    @EnableAspectJAutoProxy
    class TestConfig {

        @Bean
        fun testService(bulkheadRegistry: BulkheadRegistry): TestService = TestService(bulkheadRegistry)

        @Bean
        fun repositoryProbe(bulkheadRegistry: BulkheadRegistry): RepositoryProbe = RepositoryProbe(bulkheadRegistry)

        @Bean
        fun transactionalClassProbe(bulkheadRegistry: BulkheadRegistry): TransactionalClassProbe = TransactionalClassProbe(bulkheadRegistry)
    }

    /** 바깥·안쪽 메서드가 실행되는 동안 각각 잰 남은 퍼밋 수. */
    data class RemainingPermits(
        val outer: Int,
        val inner: Int,
    )

    @Repository
    open class RepositoryProbe(
        private val bulkheadRegistry: BulkheadRegistry,
    ) {

        open fun remainingPermits(): Int = bulkheadRegistry.bulkhead("orderDatabase").metrics.availableConcurrentCalls
    }

    @Transactional
    open class TransactionalClassProbe(
        private val bulkheadRegistry: BulkheadRegistry,
    ) {

        open fun remainingPermits(): Int = bulkheadRegistry.bulkhead("orderDatabase").metrics.availableConcurrentCalls
    }

    open class TestService(
        private val bulkheadRegistry: BulkheadRegistry,
    ) {

        @Autowired
        @Suppress("PLATFORM_CLASS_MAPPED_TO_KOTLIN")
        private lateinit var testServiceProvider: ObjectProvider<TestService>

        @Transactional
        open fun longRunningTransaction(): String {
            try {
                Thread.sleep(200)
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
            }

            return "Success"
        }

        @Transactional
        open fun outerTransaction(): RemainingPermits = RemainingPermits(
            outer = remainingPermits(),
            // 프록시를 거쳐야 Aspect가 적용되므로 자기 자신을 빈으로 꺼내 부른다.
            inner = testServiceProvider.getObject().innerTransaction(),
        )

        @Transactional
        open fun innerTransaction(): Int = remainingPermits()

        private fun remainingPermits(): Int = bulkheadRegistry.bulkhead("orderDatabase").metrics.availableConcurrentCalls

        @Transactional
        open fun exceptionTransaction() {
            throw RuntimeException("Business Error")
        }
    }
}
