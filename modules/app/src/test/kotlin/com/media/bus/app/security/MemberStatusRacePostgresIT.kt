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
import java.sql.Connection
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
    fun `정지와 탈퇴를 동시에 여러 번 보내도 마지막 상태는 탈퇴이고 실제로 바뀐 상태마다 이력이 한 줄 남는다`() = repeat(ROUNDS) { index ->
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
        val expectedHistory = listOf(MemberStatus.SUSPENDED).filter { SUCCESS in suspensions } + MemberStatus.WITHDRAWN
        assertThat(newStatusesOf(target)).describedAs(description).containsExactlyInAnyOrderElementsOf(expectedHistory)
    }

    @Test
    fun `승격과 승격할 관리자의 정지와 기존 최고 관리자의 강등이 겹쳐도 활성 최고 관리자가 남는다`() {
        val suspender = requester()

        assertMasterRemains { suspendMember(it.member, suspender) }
    }

    @Test
    fun `승격과 승격할 관리자의 탈퇴와 기존 최고 관리자의 강등이 겹쳐도 활성 최고 관리자가 남는다`() =
        assertMasterRemains { withdraw(it) }

    @Test
    fun `승격을 기다린 정지가 기존 최고 관리자의 강등 뒤에 이어지면 거절되고 승격한 관리자가 남는다`() {
        val suspender = requester()

        assertLastMasterKept { suspendMember(it.member, suspender) }
    }

    @Test
    fun `승격을 기다린 탈퇴가 기존 최고 관리자의 강등 뒤에 이어지면 거절되고 승격한 관리자가 남는다`() =
        assertLastMasterKept { withdraw(it) }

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
    fun `두 관리자가 서로를 동시에 정지하면 교착 없이 하나만 성공하고 그 정지만 반영된다`(type: MemberType) {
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
            assertThat(outcomes.filter { it == SUCCESS }).describedAs(description).hasSize(1)
            assertThat(outcomes.single { it != SUCCESS }).describedAs(description).isIn(REQUESTER_NOT_ACTIVE, LOGGED_OUT)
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
    private fun assertMasterRemains(leave: (LoggedIn) -> HttpResponse<String>) {
        val promoter = requester()
        val demoter = requester()

        repeat(ROUNDS) { index ->
            val (master, candidate) = onlyMasterAndCandidate()

            val outcomes = sendTogether(
                listOf(candidate.member, master),
                { changeRole(candidate.member, MemberType.ADMIN_MASTER, promoter) },
                { leave(candidate) },
                { changeRole(master, MemberType.ADMIN_USER, demoter) },
            )

            val description = "${index + 1}회차 승격·이탈·강등=$outcomes"
            assertThat(outcomes).describedAs(description).allMatch { it in setOf(SUCCESS, NOT_ACTIVE, LAST_MASTER, LOGGED_OUT) }
            assertThat(activeMasterCount()).describedAs(description).isPositive()
        }
    }

    /** 승격 전에 보낸 [leave]가 승격과 강등이 모두 커밋된 뒤에 이어지게 한다. 옛 역할로 판단하면 활성 최고 관리자가 사라지는 순서다 */
    private fun assertLastMasterKept(leave: (LoggedIn) -> HttpResponse<String>) {
        val promoter = requester()
        val demoter = requester()

        repeat(ROUNDS) { index ->
            val (master, candidate) = onlyMasterAndCandidate()

            val sent = inHoldingTransaction { keeper ->
                val (promotion, keeping, leaving) = inHoldingTransaction { holder ->
                    lockMembers(holder, listOf(candidate.member))
                    val promotion = submit { changeRole(candidate.member, MemberType.ADMIN_MASTER, promoter) }
                    await("승격이 후보의 행을 기다림") { blockedConnectionCount() >= 1 }
                    val keeping = pool.submit(Callable { lockMembers(keeper, listOf(candidate.member)) })
                    await("승격 다음 차례로 행을 잡을 연결이 기다림") { blockedConnectionCount() >= 2 }
                    val leaving = submit { leave(candidate) }
                    await("이탈이 마지막 차례로 후보의 행을 기다림") { blockedConnectionCount() >= 3 }
                    Triple(promotion, keeping, leaving)
                }
                keeping.get(TIMEOUT_SECONDS, TimeUnit.SECONDS)
                promotion.get(TIMEOUT_SECONDS, TimeUnit.SECONDS)
                val demotion = submit { changeRole(master, MemberType.ADMIN_USER, demoter) }
                demotion.get(TIMEOUT_SECONDS, TimeUnit.SECONDS)
                assertThat(leaving.isDone).describedAs("이탈이 강등보다 먼저 끝남").isFalse()
                listOf(promotion, demotion, leaving)
            }
            val outcomes = outcomesOf(sent)

            val description = "${index + 1}회차 승격·강등·이탈=$outcomes"
            assertThat(activeMasterCount()).describedAs(description).isEqualTo(1)
            assertThat(outcomes).describedAs(description).containsExactly(SUCCESS, SUCCESS, LAST_MASTER)
            assertThat(statusOf(candidate.member)).describedAs(description).isEqualTo(MemberStatus.ACTIVE)
        }
    }

    /** 활성 최고 관리자를 새로 만든 한 명으로 맞추고, 승격할 일반 관리자를 로그인한 상태로 함께 돌려준다 */
    private fun onlyMasterAndCandidate(): Pair<SavedMember, LoggedIn> {
        execute("UPDATE auth.member SET status = 'INACTIVE' WHERE id IN ($MASTER_IDS)")
        val master = api.saveMember(MemberType.ADMIN_MASTER)
        val candidate = sessionOf(api.saveMember(MemberType.ADMIN_USER), MemberType.ADMIN_USER, LoginSite.ADMIN)
        assertThat(activeMasterCount()).isEqualTo(1)

        return master to candidate
    }

    /** 회원 행을 잠근 채 요청을 모두 보내 겹치게 한 뒤 풀고, 결과를 "상태 코드" 문자열로 돌려준다. 5xx가 있으면 실패한다 */
    private fun sendTogether(lockedMembers: List<SavedMember>, vararg requests: () -> HttpResponse<String>): List<String> {
        val sent = inHoldingTransaction { holder ->
            lockMembers(holder, lockedMembers)
            requests.map(::submit).also(::awaitDoneOrBlocked)
        }

        return outcomesOf(sent)
    }

    private fun outcomesOf(sent: List<Future<HttpResponse<String>>>): List<String> {
        val responses = sent.map { it.get(TIMEOUT_SECONDS, TimeUnit.SECONDS) }
        val outcomes = responses.map { "${it.statusCode()} ${api.code(it)}" }
        assertThat(responses).describedAs(outcomes.toString()).allMatch { it.statusCode() < 500 }

        return outcomes
    }

    private fun submit(request: () -> HttpResponse<String>): Future<HttpResponse<String>> = pool.submit(Callable { request() })

    /** [block]이 끝날 때까지 트랜잭션을 열어 두고, 끝나면 되돌려 그동안 잡은 잠금을 푼다 */
    private fun <T> inHoldingTransaction(block: (Connection) -> T): T = dataSource.connection.use { connection ->
        connection.autoCommit = false

        try {
            block(connection)
        } finally {
            connection.rollback()
        }
    }

    private fun lockMembers(connection: Connection, members: List<SavedMember>) {
        val ids = members.joinToString { "'${it.id}'" }
        connection.createStatement().use { it.execute("SELECT id FROM auth.member WHERE id IN ($ids) ORDER BY id FOR UPDATE") }
    }

    /** 모든 요청이 끝났거나 DB 잠금을 기다릴 때까지 기다린다. 잠금을 기다리지 않고 끝난 요청(401 등)도 센다 */
    private fun awaitDoneOrBlocked(sent: List<Future<*>>) =
        await("모든 요청이 끝나거나 DB 잠금을 기다림") { sent.count { it.isDone } + blockedConnectionCount() >= sent.size }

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
        const val OVERLAP_WAIT_SECONDS = 10L
        const val POLL_MILLIS = 10L
        const val SUCCESS = "200 00000"
        const val NOT_ACTIVE = "400 A0013"
        const val NOT_INACTIVE = "400 00259"
        const val LAST_MASTER = "409 A0067"
        const val LOGGED_OUT = "401 A0031"
        const val REQUESTER_NOT_ACTIVE = "403 A0069"
        const val MASTER_IDS = "SELECT mr.member_id FROM auth.member_role mr JOIN auth.role r ON r.id = mr.role_id WHERE r.name = 'ADMIN_MASTER'"
    }
}
