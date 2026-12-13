package com.media.bus.common.logging

import org.slf4j.MDC
import java.util.UUID
import java.util.concurrent.Callable

/**
 * ## MDC(Mapped Diagnostic Context) 컨텍스트를 비동기 작업에 전파하는 유틸리티
 *
 * Virtual Thread 환경에서 CompletableFuture, @Async 등 비동기 실행 시
 * MDC 컨텍스트가 자동으로 복사되지 않는 문제를 해결한다.
 *
 * 사용 예:
 * ```
 * CompletableFuture.runAsync(MdcContextUtil.wrap {
 *     // MDC 컨텍스트가 자동으로 복사됨
 *     log.info("비동기 작업 실행")
 * })
 * ```
 */
object MdcContextUtil {

    /**
     * 요청 밖에서 도는 작업(스케줄러 등)의 한 번 실행을 묶는 ID를 `requestId` 칸에 넣고 [block]을 실행한다.
     *
     * 요청이 아니면 `[req:]`가 비어 있어 한 실행에서 나온 줄을 묶을 수 없다. `이름-짧은 난수` 형태(예: `hold-expiry-3f9a1c2b`)로 채워,
     * 같은 실행의 로그를 한 번에 찾고 요청 로그와도 구분한다. 끝나면 이전 값으로 되돌린다.
     *
     * @param name 작업 이름. 로그에서 작업 종류를 알아볼 수 있는 짧은 영문
     */
    fun <T> withJob(name: String, block: () -> T): T {
        val previous = MDC.get(MdcLoggingFilter.MDC_REQUEST_ID)
        MDC.put(MdcLoggingFilter.MDC_REQUEST_ID, "$name-${UUID.randomUUID().toString().take(JOB_ID_LENGTH)}")

        return try {
            block()
        } finally {
            if (previous != null) MDC.put(MdcLoggingFilter.MDC_REQUEST_ID, previous) else MDC.remove(MdcLoggingFilter.MDC_REQUEST_ID)
        }
    }

    private const val JOB_ID_LENGTH = 8

    /**
     * 현재 스레드의 MDC 컨텍스트를 캡처한다.
     *
     * @return 현재 MDC 컨텍스트의 복사본 (null인 경우 빈 Map 반환)
     */

    fun capture(): Map<String, String> =
        MDC.getCopyOfContextMap() ?: HashMap()

    /**
     * Runnable을 MDC 컨텍스트 전파 래퍼로 감싼다.
     * 호출 시점의 MDC를 캡처하여 실행 시점에 복원한다.
     *
     * @param runnable 감쌀 Runnable
     * @return MDC 전파가 적용된 Runnable
     */

    fun wrap(runnable: Runnable): Runnable {
        val capturedContext = capture()

        return Runnable {
            val previousContext = MDC.getCopyOfContextMap()

            try {
                MDC.setContextMap(capturedContext)
                runnable.run()
            } finally {
                // 이전 컨텍스트 복원 (스레드 풀 재사용 시 오염 방지)
                if (previousContext != null) {
                    MDC.setContextMap(previousContext)
                } else {
                    MDC.clear()
                }
            }
        }
    }

    /**
     * Callable을 MDC 컨텍스트 전파 래퍼로 감싼다.
     * 호출 시점의 MDC를 캡처하여 실행 시점에 복원한다.
     *
     * @param callable 감쌀 Callable
     * @return MDC 전파가 적용된 Callable
     */

    fun <T> wrap(callable: Callable<T>): Callable<T> {
        val capturedContext = capture()

        return Callable {
            val previousContext = MDC.getCopyOfContextMap()

            try {
                MDC.setContextMap(capturedContext)
                callable.call()
            } finally {
                // 이전 컨텍스트 복원 (스레드 풀 재사용 시 오염 방지)
                if (previousContext != null) {
                    MDC.setContextMap(previousContext)
                } else {
                    MDC.clear()
                }
            }
        }
    }
}
