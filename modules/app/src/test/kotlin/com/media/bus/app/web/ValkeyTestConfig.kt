package com.media.bus.app.web

import org.springframework.boot.test.context.TestConfiguration
import org.springframework.context.annotation.Bean
import org.springframework.test.context.DynamicPropertyRegistrar
import org.testcontainers.containers.ContainerLaunchException
import org.testcontainers.containers.GenericContainer
import org.testcontainers.containers.wait.strategy.AbstractWaitStrategy
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket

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
        waitingFor(ValkeyReplyWaitStrategy())
        withStartupAttempts(STARTUP_ATTEMPTS)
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
        private const val STARTUP_ATTEMPTS = 3
    }
}

/** 앱이 접속할 호스트 주소·포트에서 이 컨테이너의 Valkey가 AUTH에 답할 때까지 기다리고, 다른 서버가 답하면 새 포트로 다시 띄우게 실패한다 */
private class ValkeyReplyWaitStrategy : AbstractWaitStrategy() {

    override fun waitUntilReady() {
        val address = InetSocketAddress(waitStrategyTarget.host, waitStrategyTarget.getMappedPort(ValkeyContainer.PORT))
        val deadline = System.nanoTime() + startupTimeout.toNanos()

        while (System.nanoTime() < deadline) {
            val reply = auth(address)

            when {
                reply == null || reply.startsWith("-LOADING") -> Thread.sleep(RETRY_MILLIS)
                reply.startsWith("+OK") -> return
                else -> throw ContainerLaunchException("$address 에서 이 Valkey가 아닌 서버가 답했다(같은 포트를 127.0.0.1로 먼저 잡은 프로세스): ${reply.take(20)}")
            }
        }

        throw ContainerLaunchException("$address 의 Valkey가 $startupTimeout 안에 답하지 않았다")
    }

    private fun auth(address: InetSocketAddress): String? = try {
        Socket().use { socket ->
            socket.connect(address, TIMEOUT_MILLIS)
            socket.soTimeout = TIMEOUT_MILLIS
            socket.getOutputStream().write("AUTH ${ValkeyContainer.PASSWORD}\r\n".toByteArray(Charsets.US_ASCII))
            val buffer = ByteArray(64)
            val read = socket.getInputStream().read(buffer)
            if (read <= 0) null else String(buffer, 0, read, Charsets.US_ASCII)
        }
    } catch (e: IOException) {
        null
    }

    private companion object {

        const val TIMEOUT_MILLIS = 1000
        const val RETRY_MILLIS = 100L
    }
}
