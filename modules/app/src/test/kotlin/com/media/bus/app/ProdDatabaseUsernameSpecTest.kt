package com.media.bus.app

import com.media.bus.BusApplication
import com.sun.net.httpserver.HttpServer
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.catchThrowable
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import org.springframework.boot.WebApplicationType
import org.springframework.boot.builder.SpringApplicationBuilder
import org.springframework.boot.context.TypeExcludeFilter
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.context.ApplicationContextInitializer
import org.springframework.context.ConfigurableApplicationContext
import org.springframework.context.annotation.Configuration
import org.springframework.core.env.StandardEnvironment
import org.springframework.core.io.DefaultResourceLoader
import org.springframework.core.io.Resource
import org.springframework.core.type.classreading.MetadataReader
import org.springframework.core.type.classreading.MetadataReaderFactory
import tools.jackson.databind.json.JsonMapper
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.util.concurrent.CompletableFuture
import java.util.concurrent.atomic.AtomicInteger

/** 운영에서 DB 접속 계정(DB_USERNAME)이 빠지면 기본 계정으로 접속하지 않고 시작에 실패하는지 확인한다 */
@DisplayName("운영 DB 접속 계정")
class ProdDatabaseUsernameSpecTest {

    @Configuration
    class EmptyConfig

    private var secretResponse = ""

    private val aws = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        createContext("/") { exchange ->
            exchange.requestBody.readAllBytes()
            val body = secretResponse.toByteArray()
            exchange.responseHeaders.add("Content-Type", "application/x-amz-json-1.1")
            exchange.sendResponseHeaders(200, body.size.toLong())
            exchange.responseBody.use { it.write(body) }
        }
        start()
    }

    private val connections = AtomicInteger()
    private val databaseAndRedis = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))

    @AfterEach
    fun tearDown() {
        databaseAndRedis.close()
        aws.stop(0)
    }

    @Test
    @Timeout(value = 60, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    fun `운영에서 DB_USERNAME이 없으면 DB와 Redis에 접속하기 전에 시작에 실패한다`() {
        givenSecret(REQUIRED_SECRETS)
        countConnections()

        val failure = catchThrowable { runBusApplication().close() }

        val messages = generateSequence(failure) { it.cause }.mapNotNull { it.message }.joinToString("\n")
        assertThat(failure).`as`("시작 실패").isNotNull()
        assertThat(connections.get()).`as`("DB·Redis 포트로 들어온 연결 수").isZero()
        assertThat(messages).contains("DB_USERNAME")
    }

    @Test
    fun `운영에서 DB_USERNAME이 있으면 그 계정으로 접속한다`() {
        givenSecret(REQUIRED_SECRETS + ("DB_USERNAME" to "dummy-app-user"))

        assertThat(datasourceUsername("prod")).isEqualTo("dummy-app-user")
    }

    @Test
    fun `로컬에서 DB_USERNAME이 없으면 postgres 계정을 쓴다`() {
        assertThat(datasourceUsername("local")).isEqualTo("postgres")
    }

    @Test
    fun `프로필 없이 실행할 때 DB_USERNAME이 없으면 postgres 계정을 쓴다`() {
        assertThat(datasourceUsername()).isEqualTo("postgres")
    }

    private fun givenSecret(values: Map<String, String>) {
        val mapper = JsonMapper.shared()
        val secret = mapper.writeValueAsString(values)
        secretResponse = mapper.writeValueAsString(mapOf("Name" to "bus/prod", "SecretString" to secret))
    }

    private fun countConnections() {
        CompletableFuture.runAsync(
            {
                while (true) {
                    databaseAndRedis.accept().use { connections.incrementAndGet() }
                }
            },
            { Thread.startVirtualThread(it) },
        )
    }

    private fun datasourceUsername(vararg profiles: String): String? = isolated(EmptyConfig::class.java)
        .web(WebApplicationType.NONE)
        .profiles(*profiles)
        .run(*awsArguments())
        .use { it.environment.getProperty("spring.datasource.username") }

    private fun runBusApplication(): ConfigurableApplicationContext = isolated(BusApplication::class.java)
        .initializers(
            ApplicationContextInitializer<ConfigurableApplicationContext> {
                it.beanFactory.registerSingleton("testConfigurationExcludeFilter", TestConfigurationExcludeFilter())
            },
        )
        .profiles("prod")
        .run(
            *awsArguments(),
            "--DB_HOST=127.0.0.1",
            "--DB_PORT=${databaseAndRedis.localPort}",
            "--REDIS_HOST=127.0.0.1",
            "--REDIS_PORT=${databaseAndRedis.localPort}",
            "--server.port=0",
            "--management.server.port=0",
        )

    private fun isolated(source: Class<*>): SpringApplicationBuilder = SpringApplicationBuilder(source)
        .environment(EnvironmentWithoutOsVariables())
        .resourceLoader(ResourceLoaderWithoutDotEnv())

    private fun awsArguments(): Array<String> = arrayOf(
        "--spring.cloud.aws.endpoint=http://127.0.0.1:${aws.address.port}",
        "--spring.cloud.aws.credentials.access-key=dummy",
        "--spring.cloud.aws.credentials.secret-key=dummy",
    )

    /** 개발자 PC·CI의 환경변수가 결과를 바꾸지 않게 한다 */
    private class EnvironmentWithoutOsVariables : StandardEnvironment() {

        override fun getSystemEnvironment(): Map<String, Any> = emptyMap()
    }

    /** 프로젝트 루트의 .env가 결과를 바꾸지 않게 없는 파일로 돌린다 */
    private class ResourceLoaderWithoutDotEnv : DefaultResourceLoader() {

        override fun getResource(location: String): Resource =
            super.getResource(if (location.endsWith(".env")) "file:build/no-such-directory/.env" else location)
    }

    /** 앱 스캔 범위에 함께 있는 다른 테스트의 @TestConfiguration을 뺀다 */
    private class TestConfigurationExcludeFilter : TypeExcludeFilter() {

        override fun match(metadataReader: MetadataReader, metadataReaderFactory: MetadataReaderFactory): Boolean =
            metadataReader.annotationMetadata.isAnnotated(TestConfiguration::class.java.name)

        override fun equals(other: Any?): Boolean = other is TestConfigurationExcludeFilter

        override fun hashCode(): Int = javaClass.hashCode()
    }

    private companion object {

        val REQUIRED_SECRETS = mapOf(
            "DB_PASSWORD" to "dummy-db-password",
            "DB_OWNER_USERNAME" to "dummy-owner",
            "DB_OWNER_PASSWORD" to "dummy-owner-password",
            "REDIS_PASSWORD" to "dummy-redis-password",
            "CORS_ALLOWED_ORIGIN" to "http://localhost:3000",
        )
    }
}
