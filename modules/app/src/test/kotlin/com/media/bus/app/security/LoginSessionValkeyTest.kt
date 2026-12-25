package com.media.bus.app.security

import com.media.bus.app.web.BusAppContextTest
import com.media.bus.app.web.ValkeyContainer
import com.media.bus.app.web.ValkeyTestConfig
import com.media.bus.contract.entity.member.MemberType
import com.media.bus.contract.entity.member.Permission
import com.media.bus.contract.security.LoginSite
import com.media.bus.iam.admin.entity.CommissionRateHistoryTable
import com.media.bus.iam.admin.entity.ManagerCommissionTable
import com.media.bus.iam.audit.entity.AuditLogTable
import com.media.bus.iam.auth.entity.*
import com.media.bus.iam.member.entity.MemberEntity
import com.media.bus.iam.member.entity.MemberStatusHistoryTable
import com.media.bus.iam.member.entity.MemberTable
import org.assertj.core.api.Assertions.assertThat
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.SchemaUtils
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.transactions.TransactionManager
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.beans.factory.annotation.Value
import org.springframework.context.annotation.Import
import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.security.crypto.password.PasswordEncoder
import org.springframework.session.FindByIndexNameSessionRepository
import org.springframework.session.Session
import org.springframework.test.context.TestPropertySource
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate
import org.testcontainers.junit.jupiter.Testcontainers
import tools.jackson.databind.json.JsonMapper
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import java.time.Instant
import java.util.*

/** 로그인부터 로그아웃까지를 실제 Valkey와 HTTP 요청으로 확인한다 */
@BusAppContextTest
@TestPropertySource(properties = ["app.session.in-memory=false"])
@Import(ValkeyTestConfig::class)
@Testcontainers(disabledWithoutDocker = true)
@DisplayName("Valkey 로그인 세션")
class LoginSessionValkeyTest {

    @Autowired
    private lateinit var valkey: ValkeyContainer

    @Autowired
    private lateinit var sessionRepository: FindByIndexNameSessionRepository<out Session>

    @Autowired
    private lateinit var redisTemplate: StringRedisTemplate

    @Autowired
    private lateinit var passwordEncoder: PasswordEncoder

    @Autowired
    private lateinit var transactionManager: PlatformTransactionManager

    @Autowired
    private lateinit var jsonMapper: JsonMapper

    @Value("\${local.server.port}")
    private var port: Int = 0

    private val http = HttpClient.newHttpClient()

    private lateinit var member: Account
    private lateinit var admin: Account

    private data class Account(
        val id: UUID,
        val loginId: String,
    )

    @BeforeEach
    fun setUp() = inTransaction {
        TransactionManager.current().exec("CREATE SCHEMA IF NOT EXISTS auth")
        TransactionManager.current().exec("CREATE SCHEMA IF NOT EXISTS audit")
        SchemaUtils.create(
            MemberTable,
            RoleTable,
            PermissionTable,
            MemberRoleTable,
            RolePermissionTable,
            MemberStatusHistoryTable,
            ManagerCommissionTable,
            CommissionRateHistoryTable,
            AuditLogTable,
        )
        member = createAccount(MemberType.MEMBER)
        admin = createAccount(MemberType.ADMIN_MASTER, Permission.MANAGE)
    }

    private fun createAccount(type: MemberType, vararg permissions: Permission): Account {
        val loginId = "user_${UUID.randomUUID().toString().take(8)}"
        val entity = MemberEntity.create(
            loginId,
            checkNotNull(passwordEncoder.encode(PASSWORD)),
            "$loginId@example.com",
            "01012345678",
            null,
            "홍길동",
        )
        val role = RoleEntity.find { RoleTable.name eq type.name }.firstOrNull()
            ?: RoleEntity.create(type.name, type.displayName).also { role ->
                permissions.forEach { RolePermissionEntity.create(role, PermissionEntity.create(it.name, it.displayName)) }
            }
        MemberRoleEntity.create(entity, role)

        return Account(entity.id.value, loginId)
    }

    private fun <T : Any> inTransaction(block: () -> T): T = TransactionTemplate(transactionManager).execute { block() }

    /** 쿠키를 기억하는 브라우저 */
    private inner class Browser {

        val cookies = mutableMapOf<String, String>()

        fun send(
            method: String,
            path: String,
            site: LoginSite? = LoginSite.USER,
            body: String? = null,
            origin: String = if (site == LoginSite.ADMIN) ADMIN_ORIGIN else ORIGIN,
        ): HttpResponse<String> {
            val publisher = body?.let { HttpRequest.BodyPublishers.ofString(it) } ?: HttpRequest.BodyPublishers.noBody()
            val request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:$port$path"))
                .header("Content-Type", "application/json")
                .header("Origin", origin)
                .method(method, publisher)
            site?.let { request.header("X-Site", it.headerValue) }

            if (cookies.isNotEmpty()) {
                request.header("Cookie", cookies.map { (name, value) -> "$name=$value" }.joinToString("; "))
            }

            val response = http.send(request.build(), HttpResponse.BodyHandlers.ofString())
            response.headers().allValues("Set-Cookie").forEach(::remember)

            return response
        }

        private fun remember(setCookie: String) {
            val (name, value) = setCookie.substringBefore(';').split('=', limit = 2)
            if (value.isEmpty()) cookies.remove(name) else cookies[name] = value
        }

        fun logIn(
            account: Account,
            site: LoginSite = LoginSite.USER,
            password: String = PASSWORD,
        ): HttpResponse<String> {
            val path = if (site == LoginSite.ADMIN) "/api/v1/auth/admin/login" else "/api/v1/auth/login"

            return send("POST", path, site, """{"loginId":"${account.loginId}","password":"$password"}""")
        }

        fun me(site: LoginSite = LoginSite.USER): HttpResponse<String> = send("GET", "/api/v1/member/me", site)

        fun adminRoles(): HttpResponse<String> = send("GET", "/api/v1/admin/authorization/roles", LoginSite.ADMIN)

        fun sessionId(site: LoginSite = LoginSite.USER): String =
            String(Base64.getDecoder().decode(cookies.getValue(SiteSessionIdResolver.cookieName(site, secure = false))))
    }

    private fun loggedIn(account: Account = member, site: LoginSite = LoginSite.USER): Browser =
        Browser().also { assertThat(it.logIn(account, site).statusCode()).isEqualTo(200) }

    private fun assertLoggedOut(response: HttpResponse<String>) {
        assertThat(response.statusCode()).isEqualTo(401)
        assertThat(response.body()).contains("\"code\":\"A0031\"")
    }

    @Test
    fun `로그인하면 쿠키만으로 내 정보를 조회한다`() {
        val browser = Browser()

        assertLoggedOut(browser.me())
        val login = browser.logIn(member)

        assertThat(login.statusCode()).isEqualTo(200)
        assertThat(login.headers().firstValue("Set-Cookie").get())
            .startsWith("mbus_session=").contains("HttpOnly", "SameSite=Strict", "Path=/")
        assertThat(browser.me().body()).contains(member.loginId)
    }

    @Test
    fun `로그아웃하면 쿠키가 지워지고 복사해 둔 쿠키로도 들어올 수 없다`() {
        val browser = loggedIn()
        val stolen = Browser().apply { cookies.putAll(browser.cookies) }
        assertThat(stolen.me().statusCode()).isEqualTo(200)

        assertThat(browser.send("POST", "/api/v1/auth/logout").statusCode()).isEqualTo(200)

        assertThat(browser.cookies).isEmpty()
        assertLoggedOut(stolen.me())
    }

    @Test
    fun `로그인하면 이전 세션은 끝나고 세션 ID가 바뀐다`() {
        val browser = loggedIn()
        val before = Browser().apply { cookies.putAll(browser.cookies) }

        browser.logIn(member)

        assertThat(browser.sessionId()).isNotEqualTo(before.sessionId())
        assertThat(browser.me().statusCode()).isEqualTo(200)
        assertLoggedOut(before.me())
    }

    @Test
    fun `사이트 헤더가 없으면 쿠키가 있어도 403이다`() {
        val browser = loggedIn()

        listOf(
            browser.send("GET", "/api/v1/member/me", site = null),
            browser.send("DELETE", "/api/v1/member/withdraw", site = null),
            browser.send("POST", "/api/v1/auth/login", site = null, body = "{}"),
        ).forEach {
            assertThat(it.statusCode()).isEqualTo(403)
            assertThat(it.body()).contains("\"code\":\"A0032\"")
        }
        assertThat(browser.me().statusCode()).isEqualTo(200)
    }

    @Test
    fun `한 브라우저에서 일반과 관리자로 따로 로그인하고 일반 로그인으로는 관리자 API를 못 부른다`() {
        val browser = loggedIn(member)
        browser.logIn(admin, LoginSite.ADMIN)

        assertThat(browser.me(LoginSite.USER).body()).contains(member.loginId)
        assertThat(browser.me(LoginSite.ADMIN).body()).contains(admin.loginId)
        assertThat(browser.adminRoles().statusCode()).isEqualTo(200)
        val fromUserSite = browser.send("GET", "/api/v1/admin/authorization/roles", LoginSite.USER, origin = ADMIN_ORIGIN)
        assertThat(fromUserSite.statusCode()).isEqualTo(403)
        assertThat(fromUserSite.body()).contains("\"code\":\"00230\"")

        browser.send("POST", "/api/v1/auth/admin/logout", LoginSite.ADMIN)
        assertLoggedOut(browser.me(LoginSite.ADMIN))
        assertThat(browser.me(LoginSite.USER).statusCode()).isEqualTo(200)
    }

    @Test
    fun `일반 세션 ID를 관리자 쿠키에 넣어도 쓸 수 없다`() {
        val browser = loggedIn()
        browser.cookies["mbus_admin_session"] = browser.cookies.getValue("mbus_session")

        assertLoggedOut(browser.adminRoles())
    }

    @Test
    fun `비밀번호가 틀리면 401이지만 로그인은 유지되고 코드로 구분된다`() {
        val browser = loggedIn()

        val response = browser.logIn(member, password = "wrong-password")

        assertThat(response.statusCode()).isEqualTo(401)
        assertThat(response.body()).contains("\"code\":\"00221\"")
        assertThat(browser.me().statusCode()).isEqualTo(200)
    }

    @Test
    fun `비밀번호를 바꾸면 모든 기기가 바로 로그아웃된다`() {
        val phone = loggedIn()
        val pc = loggedIn()

        val changed = pc.send(
            "POST",
            "/api/v1/auth/password/change",
            body = """{"currentPassword":"$PASSWORD","newPassword":"NewPass123!"}""",
        )

        assertThat(changed.statusCode()).isEqualTo(200)
        listOf(phone, pc).forEach { assertLoggedOut(it.me()) }
    }

    @Test
    fun `탈퇴하면 탈퇴를 요청한 세션도 되살아나지 않는다`() {
        val browser = loggedIn()
        val sessionId = browser.sessionId()
        browser.send("POST", "/api/v1/auth/verify", body = """{"password":"$PASSWORD"}""")

        assertThat(browser.send("DELETE", "/api/v1/member/withdraw").statusCode()).isEqualTo(200)

        assertThat(sessionRepository.findById(sessionId)).isNull()
        assertLoggedOut(browser.me())
    }

    @Test
    fun `관리자가 역할을 바꾸면 그 회원이 바로 로그아웃된다`() {
        val browser = loggedIn(member)
        val adminBrowser = loggedIn(admin, LoginSite.ADMIN)

        val response = adminBrowser.send(
            "PUT",
            "/api/v1/admin/authorization/members/${member.id}/role",
            LoginSite.ADMIN,
            """{"roleName":"ADMIN_MASTER"}""",
        )

        assertThat(response.statusCode()).isEqualTo(200)
        assertLoggedOut(browser.me())
    }

    @Test
    fun `다른 기기의 로그인을 목록에서 골라 끊는다`() {
        val phone = loggedIn()
        val pc = loggedIn()

        val sessions = jsonMapper.readTree(pc.send("GET", "/api/v1/auth/sessions").body()).path("data")
        val phoneSession = sessions.single { !it.path("current").asBoolean() }.path("sessionId").asString()
        assertThat(sessions).hasSize(2)

        assertThat(pc.send("DELETE", "/api/v1/auth/sessions/$phoneSession").statusCode()).isEqualTo(200)

        assertLoggedOut(phone.me())
        assertThat(pc.me().statusCode()).isEqualTo(200)
    }

    @Test
    fun `남은 기기를 한 번에 끊어도 지금 기기는 유지된다`() {
        val others = List(2) { loggedIn() }
        val current = loggedIn()

        assertThat(current.send("DELETE", "/api/v1/auth/sessions").statusCode()).isEqualTo(200)

        others.forEach { assertLoggedOut(it.me()) }
        assertThat(current.me().statusCode()).isEqualTo(200)
    }

    @Test
    fun `실제 세션 ID는 응답과 감사 로그 어디에도 나오지 않는다`() {
        val browser = Browser()
        val login = browser.logIn(member)
        val sessionId = browser.sessionId()
        val list = browser.send("GET", "/api/v1/auth/sessions")
        browser.send("POST", "/api/v1/auth/logout")

        val auditLogs = inTransaction {
            AuditLogTable.selectAll().where { AuditLogTable.actorId eq member.id.toString() }
                .map { "${it[AuditLogTable.action]} ${it[AuditLogTable.targetId]} ${it[AuditLogTable.detail]}" }
        }
        assertThat(auditLogs).hasSize(2)
        assertThat(auditLogs + login.body() + list.body()).noneMatch { it.contains(sessionId) }
    }

    @Test
    fun `Valkey에는 JSON 문자열만 저장하고 아이디와 이메일은 남기지 않는다`() {
        val browser = loggedIn()

        val stored = redisTemplate.opsForHash<String, String>().entries("bus:session:sessions:${browser.sessionId()}")

        assertThat(stored).containsKeys("sessionAttr:memberType", "sessionAttr:site")
        assertThat(stored.values).allMatch { it.startsWith("\"") || it.toLongOrNull() != null }
        assertThat(stored.values).noneMatch { it.contains(member.loginId) || it.contains("example.com") }
    }

    @Test
    fun `쓰지 않으면 일반은 7일, 관리자는 30분 뒤에 만료된다`() {
        fun idleTimeout(browser: Browser, site: LoginSite) =
            checkNotNull(sessionRepository.findById(browser.sessionId(site))).maxInactiveInterval

        assertThat(idleTimeout(loggedIn(member), LoginSite.USER)).isEqualTo(Duration.ofDays(7))
        assertThat(idleTimeout(loggedIn(admin, LoginSite.ADMIN), LoginSite.ADMIN)).isEqualTo(Duration.ofMinutes(30))
    }

    @ParameterizedTest
    @ValueSource(strings = ["expires:11111111-1111-1111-1111-111111111111", "not-a-uuid", "11111111-1111-1111-1111-111111111111"])
    fun `이상한 쿠키 값을 보내도 500이 아니라 401이다`(value: String) {
        val browser = Browser()
        browser.cookies["mbus_session"] = Base64.getEncoder().encodeToString(value.toByteArray())

        assertLoggedOut(browser.me())
    }

    @Test
    fun `Valkey가 멈추면 503이고 공개 API는 동작하며 다시 살아나면 로그인이 유지된다`() {
        val browser = loggedIn()

        valkey.whilePaused {
            val me = browser.me()
            assertThat(me.statusCode()).isEqualTo(503)
            assertThat(me.body()).contains("\"code\":\"00290\"")
            assertThat(me.headers().firstValue("Access-Control-Allow-Origin")).hasValue(ORIGIN)
            assertThat(browser.logIn(member).statusCode()).isEqualTo(503)
            assertThat(Browser().logIn(member).statusCode()).isEqualTo(503)
            assertThat(browser.send("POST", "/api/v1/auth/register", body = "{}").statusCode()).isEqualTo(400)
        }

        val deadline = Instant.now() + Duration.ofSeconds(10)
        while (browser.me().statusCode() == 503 && Instant.now() < deadline) Thread.sleep(200)
        assertThat(browser.me().statusCode()).isEqualTo(200)
    }

    private companion object {

        const val PASSWORD = "Password123!"
        const val ORIGIN = "http://localhost:3000"
        const val ADMIN_ORIGIN = "http://admin.localhost:3001"
    }
}
