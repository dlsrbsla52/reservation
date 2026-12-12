package com.media.bus.app

import com.sun.net.httpserver.HttpServer
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.springframework.boot.WebApplicationType
import org.springframework.boot.builder.SpringApplicationBuilder
import org.springframework.context.ConfigurableApplicationContext
import org.springframework.context.annotation.Configuration
import tools.jackson.databind.json.JsonMapper
import java.net.InetSocketAddress
import java.util.concurrent.ConcurrentLinkedQueue

/** 운영 프로필이 AWS Secrets Manager의 값으로 설정을 채우는지 가짜 AWS 서버로 확인한다 */
@DisplayName("운영 비밀값")
class ProdSecretsTest {

    @Configuration
    class EmptyConfig

    private var response = 200 to ""
    private val requests = ConcurrentLinkedQueue<String>()

    private val aws = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        createContext("/") { exchange ->
            requests += exchange.requestBody.readAllBytes().decodeToString()
            val (status, body) = response
            exchange.responseHeaders.add("Content-Type", "application/x-amz-json-1.1")
            exchange.sendResponseHeaders(status, body.toByteArray().size.toLong())
            exchange.responseBody.use { it.write(body.toByteArray()) }
        }
        start()
    }

    @AfterEach
    fun tearDown() = aws.stop(0)

    @Test
    fun `운영 프로필은 Secrets Manager의 값을 쓴다`() {
        givenSecret(
            "DB_HOST" to "db.internal",
            "DB_PASSWORD" to "db-secret",
            "REDIS_PASSWORD" to "redis-secret",
            "DB_OWNER_USERNAME" to "owner",
            "DB_OWNER_PASSWORD" to "owner-secret",
            "iam.rate-limit.login-ip.count" to "0",
        )

        run("prod").use {
            assertThat(it.environment.getProperty("spring.datasource.password")).isEqualTo("db-secret")
            assertThat(it.environment.getProperty("spring.datasource.url")).contains("//db.internal:")
            assertThat(it.environment.getProperty("spring.liquibase.user")).isEqualTo("owner")
            assertThat(it.environment.getProperty("spring.liquibase.password")).isEqualTo("owner-secret")
            assertThat(it.environment.getProperty("spring.data.redis.password")).isEqualTo("redis-secret")
            assertThat(it.environment.getProperty("iam.rate-limit.login-ip.count")).isEqualTo("0")
            assertThat(it.environment.getProperty("cookie.secure")).isEqualTo("true")
        }
        assertThat(requests.single()).contains("bus/prod")
    }

    @Test
    fun `비밀을 읽지 못하면 시작하지 않는다`() {
        response = 400 to """{"__type":"ResourceNotFoundException","Message":"없는 비밀"}"""

        assertThatThrownBy { run("prod") }.isInstanceOf(RuntimeException::class.java)
        assertThat(requests).isNotEmpty
    }

    @Test
    fun `운영이 아니면 AWS를 부르지 않는다`() {
        run("local").close()

        assertThat(requests).isEmpty()
    }

    private fun givenSecret(vararg values: Pair<String, String>) {
        val mapper = JsonMapper.shared()
        val secret = mapper.writeValueAsString(mapOf(*values))
        response = 200 to mapper.writeValueAsString(mapOf("Name" to "bus/prod", "SecretString" to secret))
    }

    private fun run(profile: String): ConfigurableApplicationContext = SpringApplicationBuilder(EmptyConfig::class.java)
        .web(WebApplicationType.NONE)
        .profiles(profile)
        .run(
            "--spring.cloud.aws.endpoint=http://127.0.0.1:${aws.address.port}",
            "--spring.cloud.aws.credentials.access-key=dummy",
            "--spring.cloud.aws.credentials.secret-key=dummy",
        )
}
