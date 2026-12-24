package com.media.bus.app.security

import com.media.bus.app.support.LoggedIn
import com.media.bus.app.support.PartnerApiFixture
import com.media.bus.app.support.PartnerApiFixture.Companion.CHANGED_PASSWORD
import com.media.bus.app.support.PartnerApiFixture.Companion.TEMPORARY_PASSWORD
import com.media.bus.app.support.PartnerApiTestConfig
import com.media.bus.app.support.SavedMember
import com.media.bus.app.web.BusAppContextTest
import com.media.bus.app.web.answerAsEmptyRedis
import com.media.bus.app.web.siteHeader
import com.media.bus.contract.entity.member.MemberType
import com.media.bus.contract.security.LoginSite
import com.media.bus.iam.member.entity.enumerated.MemberStatus
import io.mockk.every
import io.mockk.mockk
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.EnumSource
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.util.TestPropertyValues
import org.springframework.context.ApplicationContextInitializer
import org.springframework.context.ConfigurableApplicationContext
import org.springframework.context.annotation.Import
import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.data.redis.core.ValueOperations
import org.springframework.security.crypto.password.PasswordEncoder
import org.springframework.test.context.ContextConfiguration
import java.net.http.HttpResponse
import java.sql.DriverManager
import java.sql.ResultSet
import java.time.Duration
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import javax.sql.DataSource

/** 회원 상태·역할·비밀번호를 바꾸는 요청이 겹쳐도 마지막 상태가 맞는지 실제 PostgreSQL로 확인한다(기본 비활성). 테스트 DB(member_status_race_it)를 지우고 다시 만든다 */
@EnabledIfEnvironmentVariable(named = "RESERVATION_IT_JDBC_URL", matches = ".+")
@BusAppContextTest
@ContextConfiguration(initializers = [MemberStatusRacePostgresIT.PostgresInitializer::class])
@Import(PartnerApiTestConfig::class)
@DisplayName("회원 상태 동시 변경 PostgreSQL 검증")
class MemberStatusRacePostgresIT {

    @Autowired
    private lateinit var api: PartnerApiFixture

    @Autowired
    private lateinit var redisTemplate: StringRedisTemplate

    @Autowired
    private lateinit var dataSource: DataSource

    @Autowired
    private lateinit var passwordEncoder: PasswordEncoder

    private val pool = Executors.newFixedThreadPool(MAX_REQUESTS)

    private val valueOps = mockk<ValueOperations<String, String>>(relaxUnitFun = true)

    @BeforeEach
    fun setUp() {
        redisTemplate.answerAsEmptyRedis()
        every { redisTemplate.opsForValue() } returns valueOps
        every { valueOps.get(any()) } returns null
        every { valueOps.get(match<Any> { it.toString().startsWith("member-verify:") }) } returns "verified"
    }

    @AfterEach
    fun tearDown() {
        pool.shutdownNow()
    }

    @Test
    fun `정지와 탈퇴를 동시에 여러 번 보내도 마지막 상태는 탈퇴이고 성공한 변경마다 이력이 한 줄 남는다`() = repeat(ROUNDS) { index ->
        val requester = requester()
        val target = api.saveMember(MemberType.MEMBER)
        val session = sessionOf(target, MemberType.MEMBER, LoginSite.USER)

        val outcomes = sendTogether(
            listOf(target),
            { suspendMember(target, requester) },
            { withdraw(session) },
            { suspendMember(target, requester) },
            { withdraw(session) },
        )

        val description = "${index + 1}회차 $outcomes"
        val suspensions = listOf(outcomes[0], outcomes[2])
        val withdrawals = listOf(outcomes[1], outcomes[3])
        assertThat(suspensions).describedAs(description).allMatch { it in setOf(SUCCESS, NOT_ACTIVE) }
        assertThat(withdrawals).describedAs(description).allMatch { it in setOf(SUCCESS, NOT_ACTIVE, LOGGED_OUT) }

        if (SUCCESS !in withdrawals) {
            assertThat(withdrawals).describedAs(description).containsOnly(LOGGED_OUT)
            api.assertSuccess(withdraw(sessionOf(target, MemberType.MEMBER, LoginSite.USER)))
        }

        assertThat(statusOf(target)).describedAs(description).isEqualTo(MemberStatus.WITHDRAWN)
        val expectedHistory = suspensions.filter { it == SUCCESS }.map { MemberStatus.SUSPENDED } + MemberStatus.WITHDRAWN
        assertThat(newStatusesOf(target)).describedAs(description).containsExactlyInAnyOrderElementsOf(expectedHistory)
    }

    @Test
    fun `승격과 승격할 관리자의 정지와 기존 최고 관리자의 강등이 겹쳐도 활성 최고 관리자가 남는다`() {
        val requester = requester()

        assertMasterRemains(requester) { suspendMember(it.member, requester) }
    }

    @Test
    fun `승격과 승격할 관리자의 탈퇴와 기존 최고 관리자의 강등이 겹쳐도 활성 최고 관리자가 남는다`() =
        assertMasterRemains(requester()) { withdraw(it) }

    @Test
    fun `비활성 회원의 재활성화와 정지가 겹쳐도 마지막 상태는 정지다`() = repeat(ROUNDS) { index ->
        val requester = requester()
        val target = api.saveMember(MemberType.MEMBER)
        execute("UPDATE auth.member SET status = 'INACTIVE' WHERE id = '${target.id}'")

        val (reactivation, suspension) = sendTogether(
            listOf(target),
            { reactivate(target) },
            { suspendMember(target, requester) },
        )

        val description = "${index + 1}회차 재활성화=$reactivation, 정지=$suspension"
        assertThat(reactivation).describedAs(description).isIn(SUCCESS, NOT_INACTIVE)
        assertThat(suspension).describedAs(description).isEqualTo(SUCCESS)
        assertThat(statusOf(target)).describedAs(description).isEqualTo(MemberStatus.SUSPENDED)
    }

    @ParameterizedTest
    @EnumSource(MemberType::class, names = ["ADMIN_MASTER", "ADMIN_USER"])
    fun `두 관리자가 서로를 동시에 정지해도 교착 없이 성공한 정지만 반영된다`(type: MemberType) {
        api.saveMember(MemberType.ADMIN_MASTER)

        repeat(ROUNDS) { index ->
            val first = api.saveMember(type)
            val second = api.saveMember(type)
            val firstSession = masterSessionOf(first)
            val secondSession = masterSessionOf(second)

            val outcomes = sendTogether(
                listOf(first, second),
                { suspendMember(second, firstSession) },
                { suspendMember(first, secondSession) },
            )

            val description = "${index + 1}회차 $outcomes"
            assertThat(outcomes).describedAs(description).contains(SUCCESS)
            assertThat(listOf(statusOf(second), statusOf(first)))
                .describedAs(description)
                .isEqualTo(outcomes.map { if (it == SUCCESS) MemberStatus.SUSPENDED else MemberStatus.ACTIVE })
        }
    }

    @Test
    fun `본인 비밀번호 변경과 관리자 초기화가 겹쳐도 임시 비밀번호와 변경 강제가 남는다`() = repeat(ROUNDS) { index ->
        val requester = requester()
        val target = api.saveMember(MemberType.MEMBER)
        val session = sessionOf(target, MemberType.MEMBER, LoginSite.USER)

        val (change, reset) = sendTogether(
            listOf(target),
            { api.changePassword(session.headers, target.password, CHANGED_PASSWORD) },
            { resetPassword(target, requester) },
        )

        val description = "${index + 1}회차 본인 변경=$change, 관리자 초기화=$reset"
        assertThat(reset).describedAs(description).isEqualTo(SUCCESS)
        val (hash, changeRequired) = passwordOf(target)
        assertThat(passwordEncoder.matches(TEMPORARY_PASSWORD, hash)).describedAs(description).isTrue()
        assertThat(changeRequired).describedAs(description).isTrue()
    }

    /** 활성 최고 관리자가 한 명일 때 다른 관리자의 승격, 그 관리자의 [leave], 기존 최고 관리자의 강등을 함께 보낸다 */
    private fun assertMasterRemains(requester: LoggedIn, leave: (LoggedIn) -> HttpResponse<String>) = repeat(ROUNDS) { index ->
        execute("UPDATE auth.member SET status = 'INACTIVE' WHERE id IN ($MASTER_IDS)")
        val master = api.saveMember(MemberType.ADMIN_MASTER)
        val candidate = sessionOf(api.saveMember(MemberType.ADMIN_USER), MemberType.ADMIN_USER, LoginSite.ADMIN)
        assertThat(activeMasterCount()).isEqualTo(1)

        val outcomes = sendTogether(
            listOf(candidate.member),
            { changeRole(candidate.member, MemberType.ADMIN_MASTER, requester) },
            { leave(candidate) },
            { changeRole(master, MemberType.ADMIN_USER, requester) },
        )

        val description = "${index + 1}회차 승격·이탈·강등=$outcomes"
        assertThat(outcomes).describedAs(description).allMatch { it in setOf(SUCCESS, NOT_ACTIVE, LAST_MASTER, LOGGED_OUT) }
        assertThat(activeMasterCount()).describedAs(description).isPositive()
    }

    /** 회원 행을 잠근 채 요청을 모두 보내 겹치게 한 뒤 풀고, 결과를 "상태 코드" 문자열로 돌려준다. 5xx가 있으면 실패한다 */
    private fun sendTogether(lockedMembers: List<SavedMember>, vararg requests: () -> HttpResponse<String>): List<String> {
        val ids = lockedMembers.joinToString { "'${it.id}'" }
        val sent = dataSource.connection.use { holder ->
            holder.autoCommit = false

            try {
                holder.createStatement().use { it.execute("SELECT id FROM auth.member WHERE id IN ($ids) ORDER BY id FOR UPDATE") }
                requests.map { pool.submit(Callable { it() }) }.also(::awaitDoneOrBlocked)
            } finally {
                holder.rollback()
            }
        }
        val responses = sent.map { it.get(TIMEOUT_SECONDS, TimeUnit.SECONDS) }
        val outcomes = responses.map { "${it.statusCode()} ${api.code(it)}" }
        assertThat(responses).describedAs(outcomes.toString()).allMatch { it.statusCode() < 500 }

        return outcomes
    }

    /** 모든 요청이 끝났거나 DB 잠금을 기다릴 때까지 기다린다. 제한 시간이 지나면 그대로 진행한다 */
    private fun awaitDoneOrBlocked(sent: List<Future<*>>) {
        val deadline = System.nanoTime() + Duration.ofSeconds(OVERLAP_WAIT_SECONDS).toNanos()

        while (System.nanoTime() < deadline && sent.count { it.isDone } + blockedConnectionCount() < sent.size) {
            Thread.sleep(POLL_MILLIS)
        }
    }

    private fun blockedConnectionCount(): Int = query(
        "SELECT count(*) FROM pg_stat_activity WHERE wait_event_type = 'Lock' AND datname = current_database()",
    ) { it.getInt(1) }.single()

    /** 최고 관리자 수에 들지 않도록, DB 역할은 일반 관리자이고 세션만 최고 관리자인 요청자를 만든다 */
    private fun requester(): LoggedIn = masterSessionOf(api.saveMember(MemberType.ADMIN_USER))

    private fun masterSessionOf(member: SavedMember): LoggedIn = sessionOf(member, MemberType.ADMIN_MASTER, LoginSite.ADMIN)

    private fun sessionOf(
        member: SavedMember,
        type: MemberType,
        site: LoginSite,
    ): LoggedIn = api.loggedIn(member, type, site)

    private fun suspendMember(target: SavedMember, requester: LoggedIn): HttpResponse<String> =
        api.send("PUT", "/admin/members/${target.id}/suspend", requester.headers, """{"reason":"점검"}""")

    private fun changeRole(
        target: SavedMember,
        type: MemberType,
        requester: LoggedIn,
    ): HttpResponse<String> =
        api.send("PUT", "/admin/authorization/members/${target.id}/role", requester.headers, """{"roleName":"${type.name}"}""")

    private fun resetPassword(target: SavedMember, requester: LoggedIn): HttpResponse<String> = api.send(
        "POST",
        "/admin/members/${target.id}/temporary-password",
        requester.headers,
        """{"password":"$TEMPORARY_PASSWORD"}""",
    )

    private fun reactivate(member: SavedMember): HttpResponse<String> = api.send(
        "POST",
        "/auth/reactivate",
        siteHeader(LoginSite.USER),
        """{"loginId":"${member.loginId}","password":"${member.password}"}""",
    )

    private fun withdraw(member: LoggedIn): HttpResponse<String> = api.send("DELETE", "/member/withdraw", member.headers)

    private fun statusOf(member: SavedMember): MemberStatus = api.statusOf(member.id)

    private fun newStatusesOf(member: SavedMember): List<MemberStatus> =
        query("SELECT new_status FROM auth.member_status_history WHERE member_id = '${member.id}'") { MemberStatus.valueOf(it.getString(1)) }

    private fun passwordOf(member: SavedMember): Pair<String, Boolean> =
        query("SELECT password, password_change_required FROM auth.member WHERE id = '${member.id}'") {
            it.getString(1) to it.getBoolean(2)
        }.single()

    private fun activeMasterCount(): Int =
        query("SELECT count(*) FROM auth.member WHERE status = 'ACTIVE' AND id IN ($MASTER_IDS)") { it.getInt(1) }.single()

    private fun <T> query(sql: String, read: (ResultSet) -> T): List<T> = dataSource.connection.use { connection ->
        connection.createStatement().use { statement ->
            val rows = statement.executeQuery(sql)

            buildList { while (rows.next()) add(read(rows)) }
        }
    }

    private fun execute(sql: String) {
        dataSource.connection.use { connection -> connection.createStatement().use { it.executeUpdate(sql) } }
    }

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

        const val DATABASE = "member_status_race_it"
        const val ROUNDS = 20
        const val MAX_REQUESTS = 4
        const val TIMEOUT_SECONDS = 30L
        const val OVERLAP_WAIT_SECONDS = 5L
        const val POLL_MILLIS = 10L
        const val SUCCESS = "200 00000"
        const val NOT_ACTIVE = "400 A0013"
        const val NOT_INACTIVE = "400 00259"
        const val LAST_MASTER = "409 A0067"
        const val LOGGED_OUT = "401 A0031"
        const val MASTER_IDS = "SELECT mr.member_id FROM auth.member_role mr JOIN auth.role r ON r.id = mr.role_id WHERE r.name = 'ADMIN_MASTER'"
    }
}
