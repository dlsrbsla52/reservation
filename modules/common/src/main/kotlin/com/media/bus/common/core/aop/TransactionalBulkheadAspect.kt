package com.media.bus.common.core.aop

import com.media.bus.common.configuration.BulkheadProperties
import com.media.bus.common.exceptions.ServiceException
import com.media.bus.common.result.type.CommonResult
import io.github.resilience4j.bulkhead.Bulkhead
import io.github.resilience4j.bulkhead.BulkheadRegistry
import jakarta.annotation.PostConstruct
import org.aspectj.lang.ProceedingJoinPoint
import org.aspectj.lang.annotation.Around
import org.aspectj.lang.annotation.Aspect
import org.aspectj.lang.annotation.Pointcut
import org.slf4j.LoggerFactory
import org.springframework.core.Ordered
import org.springframework.core.annotation.Order

/**
 * ## DB 동시 접근 수를 Resilience4j 세마포어 Bulkhead로 제한하는 AOP Aspect
 *
 * **실행 순서 -- @Order(HIGHEST_PRECEDENCE)**
 *
 * 반드시 Spring의 `TransactionInterceptor`보다 먼저(바깥쪽에서) 실행되어야 한다.
 * `TransactionInterceptor`는 실행 시점에 HikariCP에서 물리적 DB 커넥션을 획득하므로,
 * Bulkhead가 트랜잭션 안쪽에서 동작한다면 커넥션을 이미 점유한 채 스레드가 대기하게 되어
 * Bulkhead의 목적(커넥션 풀 고갈 방지)이 상실된다.
 *
 * **재진입 방지 -- ScopedValue**
 *
 * 동일 실행 흐름 내 중첩 `@Transactional` 호출 시 추가 퍼밋 소비를 막기 위해
 * [ScopedValue]를 사용한다. Virtual Thread 환경에서 스코프를 벗어나면 자동 해제되므로
 * `ThreadLocal`과 달리 별도 remove() 없이도 안전하다.
 */
@Aspect
@Order(Ordered.HIGHEST_PRECEDENCE)
class TransactionalBulkheadAspect(
    private val bulkheadRegistry: BulkheadRegistry,
    private val bulkheadProperties: BulkheadProperties,
) {

    private val log = LoggerFactory.getLogger(TransactionalBulkheadAspect::class.java)

    /** Bulkhead 인스턴스 캐시. databaseName은 애플리케이션 수명 동안 불변이므로 초기화 시점에 한 번만 조회한다. */
    private lateinit var bulkhead: Bulkhead

    /**
     * 설정한 이름의 Bulkhead를 찾는다. 등록되지 않은 이름이면 기동을 멈춘다.
     *
     * `bulkhead(name)`은 모르는 이름이면 기본값(동시 25, 대기 0)으로 새로 만든다. 그러면 연결 풀보다 큰 값으로 조용히 돌아
     * 풀 고갈을 막지 못하므로 이미 등록된 것만 찾는다. yml의 인스턴스는 레지스트리 빈을 만들 때 모두 등록된다.
     */
    @PostConstruct
    fun init() {
        val name = bulkheadProperties.databaseName
        val registered = bulkheadRegistry.allBulkheads
        val found = registered.find { it.name == name }

        if (found == null) {
            log.error(
                "hig.bulkhead.database-name 이 resilience4j.bulkhead.instances 에 없습니다. 설정한 이름={}, 등록된 이름={}",
                name,
                registered.map { it.name },
            )

            throw ServiceException(CommonResult.BULKHEAD_NOT_CONFIGURED)
        }

        this.bulkhead = found
    }

    companion object {

        // ScopedValue는 불변이며 특정 스코프 내에서만 값이 유효하다.
        // Virtual Thread 환경에서 ThreadLocal을 대체하는 컨텍스트 전달 수단.
        private val HAS_PERMIT: ScopedValue<Boolean> = ScopedValue.newInstance()
    }

    // Exposed 사용. Spring Data 타입(Repository) 참조 시 클래스패스 부재로 advisor 전체가 비활성화되므로 제외한다.
    @Pointcut(
        "@within(org.springframework.stereotype.Repository) || " +
            "@annotation(org.springframework.transaction.annotation.Transactional) || " +
            "@within(org.springframework.transaction.annotation.Transactional)",
    )
    fun databaseAccessLayer() {
    }

    @Around("databaseAccessLayer()")
    fun applyBulkhead(joinPoint: ProceedingJoinPoint): Any? {
        // isBound(): 현재 실행 흐름이 이미 퍼밋을 보유하고 있으면 추가 획득 없이 진행 (재진입 허용)
        if (HAS_PERMIT.isBound) {
            return joinPoint.proceed()
        }

        // acquirePermission()은 내부적으로 maxWaitDuration까지만 대기(tryAcquire)한다.
        // 시간 초과 시 즉시 BulkheadFullException을 던지므로 무한 대기가 아님.
        bulkhead.acquirePermission()

        if (log.isDebugEnabled) {
            log.debug("Bulkhead 퍼밋 획득. 남은 동시 호출 수: {}", bulkhead.metrics.availableConcurrentCalls)
        }

        try {
            // 예외 타입을 Throwable로 지정해 대상 메서드가 던진 예외를 감싸지 않고 그대로 내보낸다.
            return ScopedValue.where(HAS_PERMIT, true).call<Any?, Throwable> { joinPoint.proceed() }
        } finally {
            bulkhead.releasePermission()

            if (log.isDebugEnabled) {
                log.debug("Bulkhead 퍼밋 반납.")
            }
        }
    }
}
