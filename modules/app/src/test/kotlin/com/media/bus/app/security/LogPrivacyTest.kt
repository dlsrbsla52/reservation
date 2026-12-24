package com.media.bus.app.security

import com.media.bus.app.web.BusAppContextTest
import com.media.bus.app.web.RedisAuditMockTestConfig
import com.media.bus.app.web.answerAsEmptyRedis
import com.media.bus.contract.entity.member.MemberType
import com.media.bus.iam.auth.entity.MemberRoleTable
import com.media.bus.iam.auth.entity.RoleEntity
import com.media.bus.iam.auth.entity.RoleTable
import com.media.bus.iam.member.entity.MemberEntity
import com.media.bus.iam.member.entity.MemberTable
import io.mockk.clearMocks
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.apache.logging.log4j.Level
import org.apache.logging.log4j.LogManager
import org.apache.logging.log4j.core.LogEvent
import org.apache.logging.log4j.core.LoggerContext
import org.apache.logging.log4j.core.appender.AbstractAppender
import org.apache.logging.log4j.core.config.Configurator
import org.apache.logging.log4j.core.layout.PatternLayout
import org.assertj.core.api.Assertions.assertThat
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.SchemaUtils
import org.jetbrains.exposed.v1.jdbc.transactions.TransactionManager
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.postgresql.Driver
import org.postgresql.PGProperty
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.beans.factory.annotation.Value
import org.springframework.boot.env.YamlPropertySourceLoader
import org.springframework.context.annotation.Import
import org.springframework.core.env.MutablePropertySources
import org.springframework.core.env.PropertySourcesPropertyResolver
import org.springframework.core.io.ClassPathResource
import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.data.redis.core.ValueOperations
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import java.util.*
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** 로그 수준을 DEBUG로 켠 채 실제 요청을 보내 개인정보와 메일 토큰이 로그에 남지 않는지 확인한다 */
@BusAppContextTest
@Import(RedisAuditMockTestConfig::class)
@DisplayName("로그의 개인정보")
class LogPrivacyTest {

    @Autowired
    private lateinit var redisTemplate: StringRedisTemplate

    @Autowired
    private lateinit var transactionManager: PlatformTransactionManager

    @Value("\${local.server.port}")
    private var port: Int = 0

    private val http = HttpClient.newHttpClient()
    private val valueOps = mockk<ValueOperations<String, String>>(relaxUnitFun = true)
    private val savedKeys = mutableListOf<String>()

    private val loginId = "user_${UUID.randomUUID().toString().take(8)}"
    private val email = "$loginId@example.com"

    @BeforeEach
    fun setUp() {
        clearMocks(redisTemplate)
        redisTemplate.answerAsEmptyRedis()
        every { redisTemplate.opsForValue() } returns valueOps
        every { valueOps.get(any()) } returns null
        every { valueOps.set(capture(savedKeys), any(), any<Duration>()) } returns Unit

        inTransaction {
            TransactionManager.current().exec("CREATE SCHEMA IF NOT EXISTS auth")
            SchemaUtils.create(MemberTable, RoleTable, MemberRoleTable)

            if (RoleEntity.find { RoleTable.name eq MemberType.MEMBER.name }.empty()) {
                RoleEntity.create(MemberType.MEMBER.name, MemberType.MEMBER.displayName)
            }
        }
    }

    @Test
    fun `가입에 성공하면 이메일과 메일 인증 토큰을 남기지 않는다`() {
        val logs = logsOf { assertThat(register().statusCode()).isEqualTo(200) }

        assertThat(logs).contains("회원가입 완료").doesNotContain(*personalData())
        assertThat(logs).doesNotContain(savedToken("email-verify:"))
    }

    @Test
    fun `입력 형식이 틀려 가입에 실패해도 입력한 값을 남기지 않는다`() {
        val logs = logsOf { assertThat(register(memberType = "홍길동").statusCode()).isEqualTo(400) }

        assertThat(logs).contains("-> 400").doesNotContain(*personalData())
    }

    @Test
    fun `이미 있는 회원이라 가입에 실패해도 입력한 값을 남기지 않는다`() {
        saveMember()

        val logs = logsOf { assertThat(register().statusCode()).isEqualTo(409) }

        assertThat(logs).contains("-> 409").doesNotContain(*personalData())
    }

    @Test
    fun `비밀번호 재설정을 요청하면 재설정 토큰을 남기지 않는다`() {
        saveMember()

        val logs = logsOf {
            assertThat(send("/api/v1/auth/password-reset/request", """{"email":"$email"}""").statusCode()).isEqualTo(200)
        }

        assertThat(logs).contains("비밀번호 초기화 토큰 발급").doesNotContain(*personalData())
        assertThat(logs).doesNotContain(savedToken("password-reset:"))
    }

    @Test
    fun `로그인에 실패하면 아이디와 스택트레이스를 남기지 않는다`() {
        val logs = logsOf {
            val response = send("/api/v1/auth/login", """{"loginId":"$loginId","password":"$PASSWORD"}""", "X-Site" to "user")
            assertThat(response.statusCode()).isEqualTo(401)
        }

        assertThat(logs).contains("baseExceptionHandler", "result=00221").doesNotContain(*personalData())
        assertThat(logs).doesNotContain("ERROR", "\tat com.media.bus")
    }

    @Test
    fun `운영 DB 오류 메시지에 행의 값이 들어가지 않게 설정돼 있다`() {
        val sources = MutablePropertySources()
        YamlPropertySourceLoader().load("application", ClassPathResource("application.yml")).forEach(sources::addLast)
        val url = PropertySourcesPropertyResolver(sources).getRequiredProperty("spring.datasource.url")

        val properties = checkNotNull(Driver.parseURL(url, null))

        assertThat(PGProperty.LOG_SERVER_ERROR_DETAIL.getBoolean(properties)).isFalse()
    }

    private fun personalData() = arrayOf(loginId, email, MEMBER_NAME, PHONE_NUMBER, PASSWORD)

    private fun savedToken(prefix: String): String = savedKeys.single { it.startsWith(prefix) }.removePrefix(prefix)

    private fun saveMember() = inTransaction {
        MemberEntity.create(loginId, "encoded", email, PHONE_NUMBER, null, MEMBER_NAME).id.value
    }

    private fun register(memberType: String = MemberType.MEMBER.name): HttpResponse<String> = send(
        "/api/v1/auth/register",
        """{"memberName":"$MEMBER_NAME","loginId":"$loginId","password":"$PASSWORD","email":"$email","phoneNumber":"$PHONE_NUMBER","memberType":"$memberType"}""",
    )

    private fun send(
        path: String,
        body: String,
        vararg headers: Pair<String, String>,
    ): HttpResponse<String> {
        val request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:$port$path"))
            .header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(body))
        headers.forEach { (name, value) -> request.header(name, value) }

        return http.send(request.build(), HttpResponse.BodyHandlers.ofString())
    }

    private fun <T : Any> inTransaction(block: () -> T): T = TransactionTemplate(transactionManager).execute { block() }

    /** 블록을 실행하는 동안 앱이 남긴 모든 로그를 예외 스택트레이스까지 한 문자열로 모은다. */
    private fun logsOf(block: () -> Unit): String {
        val lines = ConcurrentLinkedQueue<String>()
        val drained = CountDownLatch(1)
        val layout = PatternLayout.newBuilder().withPattern("%-5level %logger - %msg%n%throwable").build()
        val appender = object : AbstractAppender("개인정보로그검증", null, layout, false, emptyArray()) {
            override fun append(event: LogEvent) {
                if (event.message.formattedMessage == DRAIN_MARKER) drained.countDown()
                else lines += layout.toSerializable(event)
            }
        }
        val context = LogManager.getContext(false) as LoggerContext
        appender.start()
        context.configuration.rootLogger.addAppender(appender, null, null)
        Configurator.setLevel(APP_LOGGER, Level.DEBUG)

        try {
            block()
            LogManager.getLogger(APP_LOGGER).info(DRAIN_MARKER)
            assertThat(drained.await(5, TimeUnit.SECONDS)).isTrue()
        } finally {
            context.configuration.removeLogger(APP_LOGGER)
            context.configuration.rootLogger.removeAppender(appender.name)
            context.updateLoggers()
            appender.stop()
        }

        return lines.joinToString("")
    }

    private companion object {

        const val APP_LOGGER = "com.media.bus"
        const val DRAIN_MARKER = "로그 수집 끝"
        const val MEMBER_NAME = "홍길동"
        const val PHONE_NUMBER = "01012345678"
        const val PASSWORD = "DummyPass123!"
    }
}
