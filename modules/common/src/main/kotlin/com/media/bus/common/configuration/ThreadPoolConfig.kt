package com.media.bus.common.configuration

import com.media.bus.common.logging.MdcContextUtil
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.context.annotation.Profile
import org.springframework.core.task.TaskDecorator
import org.springframework.scheduling.annotation.EnableAsync

/**
 * ## Spring Boot 4 호환 비동기 실행기 설정
 *
 * Spring Boot 4에서 `TaskExecutorConfigurations.AsyncConfigurerWrapperConfiguration`이
 * 기존 `AsyncConfigurer`를 래핑하여 두 번째 `AsyncConfigurer` 빈을 생성한다.
 * Spring Framework 7은 `AsyncConfigurer` 빈이 2개 이상이면 `IllegalStateException`을 던지므로,
 * `implements AsyncConfigurer` 대신 `TaskDecorator` 빈 등록 방식으로 전환한다.
 * Spring Boot 4는 등록된 `TaskDecorator` 빈을 자동으로 기본 async 실행기에 적용한다.
 */
@Configuration
@EnableAsync
@Profile("default", "local", "dev", "prod")
class ThreadPoolConfig {

    /**
     * `@Async` 실행기에 MDC 컨텍스트(requestId, memberId 등)를 전파하는 TaskDecorator.
     *
     * Spring Boot 4가 이 빈을 자동으로 기본 async 실행기(`applicationTaskExecutor`)에 적용한다.
     * 태스크 제출 시점에 호출 스레드의 MDC 스냅샷을 캡처하고,
     * 실행 스레드에서 복원한 뒤 작업 완료 후 정리한다.
     */
    @Bean
    fun mdcTaskDecorator(): TaskDecorator = TaskDecorator { runnable -> MdcContextUtil.wrap(runnable) }
}
