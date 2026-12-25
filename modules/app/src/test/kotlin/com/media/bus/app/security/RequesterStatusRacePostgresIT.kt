package com.media.bus.app.security

import com.media.bus.app.support.LoggedIn
import com.media.bus.app.support.PartnerApiFixture
import com.media.bus.app.support.PartnerApiTestConfig
import com.media.bus.app.support.SavedMember
import com.media.bus.app.web.BusAppContextTest
import com.media.bus.app.web.answerAsEmptyRedis
import com.media.bus.contract.entity.member.MemberType
import com.media.bus.contract.security.LoginSite
import com.media.bus.iam.member.entity.enumerated.MemberStatus
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.util.TestPropertyValues
import org.springframework.context.ApplicationContextInitializer
import org.springframework.context.ConfigurableApplicationContext
import org.springframework.context.annotation.Import
import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.test.context.ContextConfiguration
import java.net.http.HttpResponse
import java.sql.DriverManager
import java.time.Duration
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import javax.sql.DataSource

/** 정지와 겹친 요청자의 관리 요청, 같은 재설정 토큰의 겹친 확정을 실제 PostgreSQL로 확인한다(기본 비활성). 테스트 DB(requester_status_race_it)를 지우고 다시 만든다 */
@EnabledIfEnvironmentVariable(named = "RESERVATION_IT_JDBC_URL", matches = ".+")
@BusAppContextTest
@ContextConfiguration(initializers = [RequesterStatusRacePostgresIT.PostgresInitializer::class])
@Import(PartnerApiTestConfig::class)
@DisplayName("요청한 관리자의 상태와 재설정 토큰 경합 PostgreSQL 검증")
class RequesterStatusRacePostgresIT {

    @Autowired
    private lateinit var api: PartnerApiFixture

    @Autowired
    private lateinit var redisTemplate: StringRedisTemplate

    @Autowired
    private lateinit var dataSource: DataSource

    private val pool = Executors.newFixedThreadPool(REQUESTS)

    private lateinit var redis: MemoryRedis

    @BeforeEach
    fun setUp() {
        redisTemplate.answerAsEmptyRedis()
        redis = MemoryRedis(redisTemplate)
    }

    @AfterEach
    fun tearDown() {
        pool.shutdownNow()
        redisTemplate.answerAsEmptyRedis()
    }

    @Test
    fun `정지가 먼저 줄을 서면 뒤에 온 본인 해제는 거절되고 정지 상태로 남는다`() = repeat(ROUNDS) { index ->
        val a = master()
        val b = master()

        val outcomes = sendInOrder(
            listOf(a.member, b.member),
            { changeStatus("suspend", b.member, a) },
            { changeStatus("unsuspend", b.member, b) },
        )

        val description = "${index + 1}회차 정지·본인 해제=$outcomes"
        assertThat(outcomes).describedAs(description).containsExactly(SUCCESS, SELF_UNSUSPEND)
        assertThat(api.statusOf(b.member.id)).describedAs(description).isEqualTo(MemberStatus.SUSPENDED)
    }

    @Test
    fun `정지가 먼저 줄을 서면 정지된 관리자가 보낸 강등은 거절되고 역할이 그대로다`() {
        master()

        repeat(ROUNDS) { index ->
            val a = master()
            val b = master()

            val outcomes = sendInOrder(
                listOf(a.member, b.member),
                { changeStatus("suspend", b.member, a) },
                { demote(a.member, b) },
            )

            val description = "${index + 1}회차 정지·강등=$outcomes"
            assertThat(outcomes).describedAs(description).containsExactly(SUCCESS, REQUESTER_NOT_ACTIVE)
            assertThat(api.statusOf(b.member.id)).describedAs(description).isEqualTo(MemberStatus.SUSPENDED)
            assertThat(api.roleOf(a.member.id)).describedAs(description).isEqualTo(MemberType.ADMIN_MASTER.name)
        }
    }

    @Test
    fun `같은 재설정 토큰으로 확정 두 건이 겹치면 하나만 성공하고 그 비밀번호로만 로그인된다`() = repeat(ROUNDS) { index ->
        val member = api.saveMember(MemberType.MEMBER)
        val token = issueToken(member)
        val sent = whileLocked(listOf(member)) {
            NEW_PASSWORDS.map { submit { confirm(token, it) } }.also {
                await("두 확정이 모두 회원 행을 기다림") { blockedConnectionCount() >= REQUESTS }
            }
        }

        val outcomes = outcomesOf(sent)

        val description = "${index + 1}회차 확정=$outcomes"
        assertThat(outcomes).describedAs(description).containsExactlyInAnyOrder(SUCCESS, TOKEN_INVALID)
        val saved = NEW_PASSWORDS[outcomes.indexOf(SUCCESS)]
        api.assertSuccess(logIn(member, saved))
        (NEW_PASSWORDS - saved + member.password).forEach { api.assertRejected(logIn(member, it), 401, "00221") }
    }

    /** 회원 행을 모두 잠근 채 첫 요청이 기다리는 것을 확인한 뒤 둘째를 보내고, 잠금을 풀어 "상태 코드" 결과를 보낸 순서로 돌려준다 */
    private fun sendInOrder(
        lockedMembers: List<SavedMember>,
        first: () -> HttpResponse<String>,
        second: () -> HttpResponse<String>,
    ): List<String> = outcomesOf(
        whileLocked(lockedMembers) {
            val earlier = submit(first)
            await("첫 요청이 회원 행을 기다림") { blockedConnectionCount() >= 1 }
            val later = submit(second)
            await("둘째 요청이 끝나거나 회원 행을 기다림") { later.isDone || blockedConnectionCount() >= REQUESTS }
            listOf(earlier, later)
        },
    )

    private fun <T> whileLocked(members: List<SavedMember>, block: () -> T): T = dataSource.connection.use { holder ->
        val ids = members.joinToString { "'${it.id}'" }
        holder.autoCommit = false

        try {
            holder.createStatement().use { it.execute("SELECT id FROM auth.member WHERE id IN ($ids) ORDER BY id FOR UPDATE") }
            block()
        } finally {
            holder.rollback()
        }
    }

    private fun submit(request: () -> HttpResponse<String>): Future<HttpResponse<String>> = pool.submit(Callable { request() })

    private fun outcomesOf(sent: List<Future<HttpResponse<String>>>): List<String> =
        sent.map { it.get(TIMEOUT_SECONDS, TimeUnit.SECONDS) }.map { "${it.statusCode()} ${api.code(it)}" }

    /** 조건이 될 때까지 기다린다. 제한 시간 안에 되지 않으면 요청이 겹치지 않은 것이므로 실패한다 */
    private fun await(state: String, reached: () -> Boolean) {
        val deadline = System.nanoTime() + Duration.ofSeconds(OVERLAP_WAIT_SECONDS).toNanos()
        var done = reached()

        while (!done && System.nanoTime() < deadline) {
            Thread.sleep(POLL_MILLIS)
            done = reached()
        }

        assertThat(done).describedAs(state).isTrue()
    }

    private fun blockedConnectionCount(): Int = dataSource.connection.use { connection ->
        connection.createStatement().use { statement ->
            statement.executeQuery("SELECT count(*) FROM pg_stat_activity WHERE wait_event_type = 'Lock' AND datname = current_database()")
                .use {
                    it.next()
                    it.getInt(1)
                }
        }
    }

    private fun master(): LoggedIn = api.loggedIn(api.saveMember(MemberType.ADMIN_MASTER), MemberType.ADMIN_MASTER, LoginSite.ADMIN)

    private fun changeStatus(
        action: String,
        target: SavedMember,
        requester: LoggedIn,
    ): HttpResponse<String> = api.send("PUT", "/admin/members/${target.id}/$action", requester.headers, """{"reason":"점검"}""")

    private fun demote(target: SavedMember, requester: LoggedIn): HttpResponse<String> =
        api.send("PUT", "/admin/authorization/members/${target.id}/role", requester.headers, """{"roleName":"ADMIN_USER"}""")

    private fun issueToken(member: SavedMember): String = redis.resetTokensBy {
        api.assertSuccess(api.send("POST", "/auth/password-reset/request", emptyMap(), """{"loginId":"${member.loginId}"}"""))
    }.single()

    private fun confirm(token: String, newPassword: String): HttpResponse<String> = api.send(
        "POST",
        "/auth/password-reset/confirm",
        emptyMap(),
        """{"token":"$token","newPassword":"$newPassword"}""",
    )

    private fun logIn(member: SavedMember, password: String): HttpResponse<String> =
        api.requestLogIn(member.loginId, password, LoginSite.USER)

    /** 빈 테스트 DB를 만들고 H2 설정을 그 DB로 덮어 앱이 시작할 때 changelog를 적용하게 한다 */
    class PostgresInitializer : ApplicationContextInitializer<ConfigurableApplicationContext> {

        override fun initialize(applicationContext: ConfigurableApplicationContext) {
            val adminUrl = System.getenv("RESERVATION_IT_JDBC_URL")
            val user = System.getenv("RESERVATION_IT_DB_USER") ?: "postgres"
            val password = System.getenv("RESERVATION_IT_DB_PASSWORD") ?: "it"

            DriverManager.getConnection(adminUrl, user, password).use { connection ->
                connection.createStatement().use {
                    it.execute("DROP DATABASE IF EXISTS $DATABASE WITH (FORCE)")
                    it.execute("CREATE DATABASE $DATABASE")
                }
            }

            TestPropertyValues.of(
                mapOf(
                    "spring.datasource.url" to "${adminUrl.substringBeforeLast('/')}/$DATABASE",
                    "spring.datasource.driver-class-name" to "org.postgresql.Driver",
                    "spring.datasource.username" to user,
                    "spring.datasource.password" to password,
                    "spring.liquibase.enabled" to "true",
                ),
            ).applyTo(applicationContext)
        }
    }

    private companion object {

        const val DATABASE = "requester_status_race_it"
        const val ROUNDS = 10
        const val REQUESTS = 2
        const val TIMEOUT_SECONDS = 30L
        const val OVERLAP_WAIT_SECONDS = 10L
        const val POLL_MILLIS = 10L
        const val SUCCESS = "200 00000"
        const val SELF_UNSUSPEND = "400 A0068"
        const val REQUESTER_NOT_ACTIVE = "403 A0069"
        const val TOKEN_INVALID = "400 A0008"
        val NEW_PASSWORDS = listOf("FirstPass123!", "SecondPass123!")
    }
}
