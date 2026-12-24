package com.media.bus.common.core.aop

import com.media.bus.common.autoconfigure.CommonCoreAutoConfiguration
import com.media.bus.common.exceptions.ServiceException
import com.media.bus.common.result.type.CommonResult
import io.github.resilience4j.bulkhead.BulkheadRegistry
import io.github.resilience4j.springboot.bulkhead.autoconfigure.BulkheadAutoConfiguration
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.config.BeanPostProcessor
import org.springframework.boot.autoconfigure.AutoConfigurations
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.boot.test.context.runner.ApplicationContextRunner
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.EnableAspectJAutoProxy
import org.springframework.stereotype.Repository
import java.util.function.Supplier

/**
 * ## `hig.bulkhead.database-name` 검증
 *
 * 이름이 틀리면 Resilience4j가 기본값 Bulkhead를 새로 만들어 연결 풀 보호가 조용히 사라진다.
 * 실제 자동 설정을 올려 틀린 이름이면 기동이 멈추는지 확인한다.
 */
@DisplayName("Bulkhead 이름 검증")
class BulkheadNameSpecTest {

    /** 실행 중에 남은 퍼밋 수를 재는 DB 접근 빈. */
    @Repository
    open class PermitProbe(
        private val registry: BulkheadRegistry,
    ) {

        open fun remainingPermits(): Int = registry.bulkhead(REGISTERED_NAME).metrics.availableConcurrentCalls
    }

    @TestConfiguration(proxyBeanMethods = false)
    @EnableAspectJAutoProxy(proxyTargetClass = true)
    open class ProbeConfig {

        @Bean
        open fun permitProbe(registry: BulkheadRegistry): PermitProbe = PermitProbe(registry)
    }

    /** 기동에 실패한 컨텍스트에서는 빈을 꺼낼 수 없으므로 만들어진 레지스트리를 따로 잡아 둔다. */
    private class RegistryCapture : BeanPostProcessor {

        val registries = mutableListOf<BulkheadRegistry>()

        override fun postProcessAfterInitialization(bean: Any, beanName: String): Any {
            if (bean is BulkheadRegistry) registries += bean

            return bean
        }
    }

    private val capture = RegistryCapture()

    private val runner = ApplicationContextRunner()
        .withConfiguration(AutoConfigurations.of(BulkheadAutoConfiguration::class.java, CommonCoreAutoConfiguration::class.java))
        .withUserConfiguration(ProbeConfig::class.java)
        .withBean("registryCapture", RegistryCapture::class.java, Supplier { capture })
        .withPropertyValues(
            "resilience4j.bulkhead.instances.$REGISTERED_NAME.maxConcurrentCalls=3",
            "resilience4j.bulkhead.instances.$REGISTERED_NAME.maxWaitDuration=0ms",
        )

    @Test
    fun `등록되지 않은 이름이면 기동이 실패하고 레지스트리에 그 이름이 생기지 않는다`() {
        runner.withPropertyValues("hig.bulkhead.database-name=$UNKNOWN_NAME").run { context ->
            val causes = generateSequence(context.startupFailure) { it.cause }.toList()

            assertThat(causes.filterIsInstance<ServiceException>().map { it.result })
                .containsExactly(CommonResult.BULKHEAD_NOT_CONFIGURED)
            assertThat(CommonResult.BULKHEAD_NOT_CONFIGURED.code).isEqualTo("00271")
            assertThat(capture.registries.single().allBulkheads.map { it.name }).containsExactly(REGISTERED_NAME)
        }
    }

    @Test
    fun `등록된 이름이면 기동하고 설정한 동시 처리 수가 적용된다`() {
        runner.withPropertyValues("hig.bulkhead.database-name=$REGISTERED_NAME").run { context ->
            assertThat(context.startupFailure).isNull()

            val bulkhead = context.getBean(BulkheadRegistry::class.java).bulkhead(REGISTERED_NAME)
            assertThat(bulkhead.bulkheadConfig.maxConcurrentCalls).isEqualTo(3)
            assertThat(context.getBean(PermitProbe::class.java).remainingPermits()).isEqualTo(2)
            assertThat(bulkhead.metrics.availableConcurrentCalls).isEqualTo(3)
        }
    }

    private companion object {

        const val REGISTERED_NAME = "probeDatabase"
        const val UNKNOWN_NAME = "probeDatabaseTypo"
    }
}
