package com.media.bus.app.web

import org.springframework.boot.test.context.TestConfiguration
import org.springframework.context.annotation.Bean
import org.springframework.test.context.DynamicPropertyRegistrar
import org.testcontainers.containers.GenericContainer

/** 비밀번호를 건 Valkey 컨테이너에 앱을 연결하는 테스트 설정 */
@TestConfiguration(proxyBeanMethods = false)
class ValkeyTestConfig {

    @Bean(initMethod = "start", destroyMethod = "stop")
    fun valkey(): ValkeyContainer = ValkeyContainer()

    @Bean
    fun valkeyProperties(valkey: ValkeyContainer): DynamicPropertyRegistrar = DynamicPropertyRegistrar { registry ->
        registry.add("spring.data.redis.host") { valkey.host }
        registry.add("spring.data.redis.port") { valkey.getMappedPort(ValkeyContainer.PORT) }
        registry.add("spring.data.redis.password") { ValkeyContainer.PASSWORD }
    }
}

/** 운영과 같은 버전의 Valkey */
class ValkeyContainer : GenericContainer<ValkeyContainer>("valkey/valkey:8.1.6") {

    init {
        withExposedPorts(PORT)
        withCommand("valkey-server", "--requirepass", PASSWORD)
    }

    /** 응답하지 않는 상태를 만들고, 작업이 끝나면 되돌린다. */
    fun whilePaused(action: () -> Unit) {
        dockerClient.pauseContainerCmd(containerId).exec()
        try {
            action()
        } finally {
            dockerClient.unpauseContainerCmd(containerId).exec()
        }
    }

    companion object {
        const val PORT = 6379
        const val PASSWORD = "test-only-password"
    }
}
