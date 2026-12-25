package com.media.bus.app.security

import com.media.bus.app.web.BusAppContextTest
import com.media.bus.app.web.ValkeyTestConfig
import com.media.bus.app.web.logIn
import com.media.bus.app.web.siteHeader
import com.media.bus.contract.entity.member.MemberType
import com.media.bus.contract.security.LoginSite
import com.media.bus.contract.security.MemberPrincipal
import com.media.bus.iam.audit.entity.AuditLogTable
import com.media.bus.iam.auth.entity.*
import com.media.bus.iam.member.entity.MemberEntity
import com.media.bus.iam.member.entity.MemberTable
import org.assertj.core.api.Assertions.assertThat
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.SchemaUtils
import org.jetbrains.exposed.v1.jdbc.transactions.TransactionManager
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.beans.factory.annotation.Value
import org.springframework.context.annotation.Import
import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.security.crypto.password.PasswordEncoder
import org.springframework.session.FindByIndexNameSessionRepository
import org.springframework.session.MapSession
import org.springframework.test.context.TestPropertySource
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate
import org.testcontainers.junit.jupiter.Testcontainers
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.util.*

/** 인증 API 호출 제한을 실제 Valkey와 요청으로 확인한다 */
@BusAppContextTest
@TestPropertySource(
    properties = [
        "iam.rate-limit.login-ip.count=6",
        "iam.rate-limit.login-id.count=4",
        "iam.rate-limit.password-check.count=2",
        "iam.rate-limit.register-ip.count=2",
        "iam.rate-limit.password-reset-ip.count=20",
        "iam.rate-limit.password-reset-target.count=2",
        "iam.rate-limit.password-reset-token-ip.count=2",
    ],
)
@Import(ValkeyTestConfig::class)
@Testcontainers(disabledWithoutDocker = true)
@DisplayName("인증 API 호출 제한")
class AuthRateLimitTest {

    @Autowired
    private lateinit var redisTemplate: StringRedisTemplate

    @Autowired
    private lateinit var sessionRepository: FindByIndexNameSessionRepository<MapSession>

    @Autowired
    private lateinit var passwordEncoder: PasswordEncoder

    @Autowired
    private lateinit var transactionManager: PlatformTransactionManager

    @Value("\${local.server.port}")
    private var port: Int = 0

    private val http = HttpClient.newHttpClient()

    private lateinit var loginId: String
    private lateinit var memberId: UUID

    @BeforeEach
    fun setUp() {
        redisTemplate.delete(redisTemplate.keys("*"))
        loginId = "user_${UUID.randomUUID().toString().take(8)}"
        memberId = inTransaction {
            listOf("auth", "audit").forEach { TransactionManager.current().exec("CREATE SCHEMA IF NOT EXISTS $it") }
            SchemaUtils.create(MemberTable, RoleTable, PermissionTable, MemberRoleTable, RolePermissionTable, AuditLogTable)
            val member = MemberEntity.create(
                loginId,
                checkNotNull(passwordEncoder.encode(PASSWORD)),
                "$loginId@example.com",
                "01012345678",
                null,
                "홍길동",
            )
            val role = RoleEntity.find { RoleTable.name eq MemberType.MEMBER.name }.firstOrNull()
                ?: RoleEntity.create(MemberType.MEMBER.name, MemberType.MEMBER.displayName)
            MemberRoleEntity.create(member, role)
            member.id.value
        }
    }

    @Test
    fun `로그인과 재활성화 네 API를 섞어 불러도 아이디별로 합쳐서 센다`() {
        val paths = listOf("/login", "/reactivate", "/admin/login", "/admin/reactivate")

        paths.forEachIndexed { index, path -> assertThat(tryPassword(path, ip = "203.0.113.$index").statusCode()).isEqualTo(401) }

        paths.forEach { assertRateLimited(tryPassword(it, ip = "203.0.113.99")) }
        assertRateLimited(tryPassword("/login", ip = "203.0.113.99", password = PASSWORD))
        assertThat(tryPassword("/login", id = "another", ip = "203.0.113.98").statusCode()).isEqualTo(401)
    }

    @Test
    fun `로그인에 성공하면 아이디 횟수만 지우고 IP 횟수는 남긴다`() {
        repeat(3) { assertThat(tryPassword("/login").statusCode()).isEqualTo(401) }
        assertThat(tryPassword("/login", password = PASSWORD).statusCode()).isEqualTo(200)
        repeat(2) { assertThat(tryPassword("/login").statusCode()).isEqualTo(401) }

        assertRateLimited(tryPassword("/login", id = "another"))
        assertThat(tryPassword("/login", ip = "203.0.113.99").statusCode()).isEqualTo(401)
    }

    @Test
    fun `본인 확인과 비밀번호 변경은 회원별로 합쳐서 세고 성공하면 지운다`() {
        val session = session(memberId)
        fun verify(password: String) = post("/verify", """{"password":"$password"}""", session)
        fun change() = post("/password/change", """{"currentPassword":"$WRONG","newPassword":"ChangedPass123!"}""", session)

        assertThat(verify(WRONG).statusCode()).isEqualTo(401)
        assertThat(verify(PASSWORD).statusCode()).isEqualTo(200)
        assertThat(verify(WRONG).statusCode()).isEqualTo(401)
        assertThat(change().statusCode()).isEqualTo(401)

        assertRateLimited(verify(PASSWORD))
        assertRateLimited(change())
        assertThat(post("/verify", """{"password":"$WRONG"}""", session(UUID.randomUUID())).statusCode()).isEqualTo(401)
    }

    @Test
    fun `가입은 IP별로 센다`() {
        repeat(2) { assertThat(register("new${it}_$loginId").statusCode()).isEqualTo(200) }

        assertRateLimited(register("new2_$loginId"))
        assertThat(register("new3_$loginId", ip = "203.0.113.99").statusCode()).isEqualTo(200)
    }

    @Test
    fun `재설정 요청은 회원이 있든 없든 응답이 같다`() {
        fun request(id: String) = List(3) { post("/password-reset/request", """{"loginId":"$id"}""") }

        val member = request(loginId)
        val stranger = request("no_such_member")

        assertThat(member.map { it.statusCode() }).containsExactly(200, 200, 429)
        assertThat(stranger.map { it.statusCode() }).isEqualTo(member.map { it.statusCode() })
        assertThat(stranger.first().body()).isEqualTo(member.first().body())
    }

    @Test
    fun `아이디와 이메일로 번갈아 요청해도 같은 회원이면 조용히 발송만 멈춘다`() {
        val responses = List(2) {
            listOf(
                post("/password-reset/request", """{"loginId":"$loginId"}"""),
                post("/password-reset/request", """{"email":"$loginId@example.com"}"""),
            )
        }.flatten()

        assertThat(responses.map { it.statusCode() }).containsOnly(200)
        val tokens = redisTemplate.keys("password-reset:*")
            .filter { redisTemplate.opsForValue().get(it).orEmpty().startsWith("$memberId:") }
        assertThat(tokens).hasSize(2)
    }

    @Test
    fun `재설정 토큰 확인과 확정은 IP별로 합쳐서 센다`() {
        val verify = { post("/password-reset/verify", """{"token":"guess"}""") }
        val confirm = { post("/password-reset/confirm", """{"token":"guess","newPassword":"ChangedPass123!"}""") }

        assertThat(verify().statusCode()).isEqualTo(400)
        assertThat(confirm().statusCode()).isEqualTo(400)
        assertRateLimited(verify())
        assertRateLimited(confirm())
    }

    @Test
    fun `Valkey 키에 아이디와 이메일과 IP 원문이 없고 모두 시간이 지나면 지워진다`() {
        tryPassword("/login")
        post("/password-reset/request", """{"loginId":"$loginId","email":"$loginId@example.com"}""")

        val keys = redisTemplate.keys("iam:rate-limit:*")
        assertThat(keys).hasSizeGreaterThanOrEqualTo(6).noneMatch { it.contains(loginId) || it.contains(IP) }
        assertThat(keys.map { redisTemplate.getExpire(it) }).allMatch { it > 0 }
    }

    private fun assertRateLimited(response: HttpResponse<String>) {
        assertThat(response.statusCode()).isEqualTo(429)
        assertThat(response.body()).contains("\"code\":\"A0033\"")
    }

    private fun tryPassword(
        path: String,
        id: String = loginId,
        ip: String = IP,
        password: String = WRONG,
    ) = post(
        path,
        """{"loginId":"$id","password":"$password"}""",
        siteHeader(if (path.startsWith("/admin")) LoginSite.ADMIN else LoginSite.USER),
        ip,
    )

    private fun register(id: String, ip: String = IP) = post(
        "/register",
        """{"memberName":"홍길동","loginId":"$id","password":"$PASSWORD","email":"$id@example.com","phoneNumber":"01012345678","memberType":"MEMBER"}""",
        ip = ip,
    )

    private fun session(id: UUID): Map<String, String> =
        sessionRepository.logIn(MemberPrincipal(id, MemberType.MEMBER, true, emptySet(), LoginSite.USER))

    private fun post(
        path: String,
        body: String,
        headers: Map<String, String> = emptyMap(),
        ip: String = IP,
    ): HttpResponse<String> {
        val request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:$port/api/v1/auth$path"))
            .header("Content-Type", "application/json")
            .header("X-Forwarded-For", ip)
            .POST(HttpRequest.BodyPublishers.ofString(body))
        headers.forEach { (name, value) -> request.header(name, value) }

        return http.send(request.build(), HttpResponse.BodyHandlers.ofString())
    }

    private fun <T : Any> inTransaction(block: () -> T): T = TransactionTemplate(transactionManager).execute { block() }

    private companion object {

        const val IP = "203.0.113.10"
        const val PASSWORD = "DummyPass123!"
        const val WRONG = "WrongPass123!"
    }
}
