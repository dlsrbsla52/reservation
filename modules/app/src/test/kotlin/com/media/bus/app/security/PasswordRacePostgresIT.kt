package com.media.bus.app.security

import com.media.bus.app.support.LoggedIn
import com.media.bus.app.support.PartnerApiFixture
import com.media.bus.app.support.PartnerApiFixture.Companion.CHANGED_PASSWORD
import com.media.bus.app.support.PartnerApiFixture.Companion.TEMPORARY_PASSWORD
import com.media.bus.app.support.PartnerApiTestConfig
import com.media.bus.app.support.SavedMember
import com.media.bus.app.web.BusAppContextTest
import com.media.bus.app.web.answerAsEmptyRedis
import com.media.bus.contract.entity.member.MemberType
import com.media.bus.contract.security.LoginSite
import com.media.bus.iam.member.entity.MemberEntity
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
import org.springframework.security.crypto.password.PasswordEncoder
import org.springframework.test.context.ContextConfiguration
import java.net.http.HttpResponse
import java.sql.DriverManager
import java.time.Duration
import java.util.*
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import javax.sql.DataSource

/** 관리자가 준 임시 비밀번호가 겹친 재설정 확정이나 본인 변경에 덮이지 않는지 실제 PostgreSQL로 확인한다(기본 비활성). 테스트 DB(password_race_it)를 지우고 다시 만든다 */
@EnabledIfEnvironmentVariable(named = "RESERVATION_IT_JDBC_URL", matches = ".+")
@BusAppContextTest
@ContextConfiguration(initializers = [PasswordRacePostgresIT.PostgresInitializer::class])
@Import(PartnerApiTestConfig::class)
@DisplayName("임시 비밀번호 경합 PostgreSQL 검증")
class PasswordRacePostgresIT {

    @Autowired
    private lateinit var api: PartnerApiFixture

    @Autowired
    private lateinit var redisTemplate: StringRedisTemplate

    @Autowired
    private lateinit var dataSource: DataSource

    @Autowired
    private lateinit var passwordEncoder: PasswordEncoder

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
    fun `관리자 초기화를 기다린 재설정 확정은 거절되고 임시 비밀번호와 변경 강제가 남는다`() = repeat(ROUNDS) { index ->
        val admin = api.admin()
        val member = api.saveMember(MemberType.MEMBER, passwordChangeRequired = true)
        val token = issueToken(member)

        val outcomes = sendInOrder(member, { resetByAdmin(member, admin) }, { confirm(token) })

        assertTemporaryPasswordKept(member, "${index + 1}회차 초기화·확정=$outcomes")
        assertThat(outcomes).describedAs("${index + 1}회차 초기화·확정").containsExactly(SUCCESS, TOKEN_INVALID)
    }

    @Test
    fun `재설정 확정을 기다린 관리자 초기화는 임시 비밀번호와 변경 강제를 남긴다`() = repeat(ROUNDS) { index ->
        val admin = api.admin()
        val member = api.saveMember(MemberType.MEMBER, passwordChangeRequired = true)
        val token = issueToken(member)

        val outcomes = sendInOrder(member, { confirm(token) }, { resetByAdmin(member, admin) })

        assertTemporaryPasswordKept(member, "${index + 1}회차 확정·초기화=$outcomes")
        assertThat(outcomes).describedAs("${index + 1}회차 확정·초기화").containsExactly(SUCCESS, SUCCESS)
    }

    @Test
    fun `본인 비밀번호 변경을 기다린 파트너 재발급은 임시 비밀번호와 변경 강제를 남긴다`() {
        val admin = api.admin()
        val agencyId = api.saveAgency()

        repeat(ROUNDS) { index ->
            val partner = partnerOf(agencyId, admin)

            val outcomes = sendInOrder(partner.member, { changeOwn(partner) }, { reissue(agencyId, partner.member, admin) })

            assertTemporaryPasswordKept(partner.member, "${index + 1}회차 본인 변경·재발급=$outcomes")
            assertThat(outcomes).describedAs("${index + 1}회차 본인 변경·재발급").containsExactly(SUCCESS, SUCCESS)
        }
    }

    @Test
    fun `파트너 재발급을 기다린 본인 비밀번호 변경은 거절되고 임시 비밀번호와 변경 강제가 남는다`() {
        val admin = api.admin()
        val agencyId = api.saveAgency()

        repeat(ROUNDS) { index ->
            val partner = partnerOf(agencyId, admin)

            val outcomes = sendInOrder(partner.member, { reissue(agencyId, partner.member, admin) }, { changeOwn(partner) })

            assertTemporaryPasswordKept(partner.member, "${index + 1}회차 재발급·본인 변경=$outcomes")
            assertThat(outcomes).describedAs("${index + 1}회차 재발급·본인 변경").containsExactly(SUCCESS, PASSWORD_MISMATCH)
        }
    }

    private fun assertTemporaryPasswordKept(member: SavedMember, description: String) {
        val (hash, changeRequired) = api.inTransaction { MemberEntity[member.id].let { it.password to it.passwordChangeRequired } }

        assertThat(passwordEncoder.matches(TEMPORARY_PASSWORD, hash)).describedAs("$description, 임시 비밀번호").isTrue()
        assertThat(changeRequired).describedAs("$description, 변경 강제").isTrue()
    }

    /** 회원 행을 잠근 채 두 요청을 차례로 줄 세우고, 둘 다 기다리는 것을 확인한 뒤 풀어 "상태 코드" 결과를 보낸 순서로 돌려준다 */
    private fun sendInOrder(
        lockedMember: SavedMember,
        first: () -> HttpResponse<String>,
        second: () -> HttpResponse<String>,
    ): List<String> = whileLocked(lockedMember) {
        val earlier = submit(first)
        await("첫 요청이 회원 행을 기다림") { blockedConnectionCount() >= 1 }
        val later = submit(second)
        await("둘째 요청도 회원 행을 기다림") { blockedConnectionCount() >= REQUESTS }
        listOf(earlier, later)
    }.map { it.get(TIMEOUT_SECONDS, TimeUnit.SECONDS) }.map { "${it.statusCode()} ${api.code(it)}" }

    private fun <T> whileLocked(member: SavedMember, block: () -> T): T = dataSource.connection.use { holder ->
        holder.autoCommit = false

        try {
            holder.createStatement().use { it.execute("SELECT id FROM auth.member WHERE id = '${member.id}' FOR UPDATE") }
            block()
        } finally {
            holder.rollback()
        }
    }

    private fun submit(request: () -> HttpResponse<String>): Future<HttpResponse<String>> = pool.submit(Callable { request() })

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

    private fun issueToken(member: SavedMember): String = redis.resetTokensBy {
        api.assertSuccess(api.send("POST", "/auth/password-reset/request", emptyMap(), """{"loginId":"${member.loginId}"}"""))
    }.single()

    private fun confirm(token: String): HttpResponse<String> = api.send(
        "POST",
        "/auth/password-reset/confirm",
        emptyMap(),
        """{"token":"$token","newPassword":"$RESET_PASSWORD"}""",
    )

    private fun resetByAdmin(member: SavedMember, admin: LoggedIn): HttpResponse<String> =
        api.send("POST", "/admin/members/${member.id}/temporary-password", admin.headers, TEMPORARY_BODY)

    private fun reissue(
        agencyId: UUID,
        partner: SavedMember,
        admin: LoggedIn,
    ): HttpResponse<String> =
        api.send("POST", "${api.accountsPath(agencyId)}/${partner.id}/temporary-password", admin.headers, TEMPORARY_BODY)

    private fun changeOwn(partner: LoggedIn): HttpResponse<String> =
        api.changePassword(partner.headers, partner.member.password, CHANGED_PASSWORD)

    /** 첫 비밀번호를 아직 바꾸지 않아 변경 강제가 켜진 파트너를 로그인한 상태로 만든다 */
    private fun partnerOf(agencyId: UUID, admin: LoggedIn): LoggedIn =
        api.loggedIn(api.createPartner(agencyId, admin), MemberType.PARTNER, LoginSite.ADMIN)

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

        const val DATABASE = "password_race_it"
        const val ROUNDS = 10
        const val REQUESTS = 2
        const val TIMEOUT_SECONDS = 30L
        const val OVERLAP_WAIT_SECONDS = 10L
        const val POLL_MILLIS = 10L
        const val SUCCESS = "200 00000"
        const val TOKEN_INVALID = "400 A0008"
        const val PASSWORD_MISMATCH = "401 A0015"
        const val RESET_PASSWORD = "ResetPass123!"
        const val TEMPORARY_BODY = """{"password":"$TEMPORARY_PASSWORD"}"""
    }
}
