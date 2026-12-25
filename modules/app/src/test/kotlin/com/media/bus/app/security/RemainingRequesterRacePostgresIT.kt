package com.media.bus.app.security

import com.media.bus.app.support.LoggedIn
import com.media.bus.app.support.PartnerApiFixture
import com.media.bus.app.support.PartnerApiTestConfig
import com.media.bus.app.support.SavedMember
import com.media.bus.app.web.BusAppContextTest
import com.media.bus.contract.entity.member.Permission
import com.media.bus.iam.auth.entity.RoleEntity
import com.media.bus.iam.auth.entity.RolePermissionEntity
import com.media.bus.iam.auth.entity.RolePermissionTable
import com.media.bus.iam.member.entity.enumerated.MemberStatus
import com.media.bus.iam.partner.entity.SalesAgencyMemberTable
import org.assertj.core.api.Assertions.assertThat
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.util.TestPropertyValues
import org.springframework.context.ApplicationContextInitializer
import org.springframework.context.ConfigurableApplicationContext
import org.springframework.context.annotation.Import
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

/** 정지와 겹친 요청자의 계정 생성·권한 할당, 서로를 끊는 강제 로그아웃을 실제 PostgreSQL로 확인한다(기본 비활성). 테스트 DB(remaining_requester_race_it)를 지우고 다시 만든다 */
@EnabledIfEnvironmentVariable(named = "RESERVATION_IT_JDBC_URL", matches = ".+")
@BusAppContextTest
@ContextConfiguration(initializers = [RemainingRequesterRacePostgresIT.PostgresInitializer::class])
@Import(PartnerApiTestConfig::class)
@DisplayName("파트너 계정·역할 권한·강제 로그아웃 요청자의 경합 PostgreSQL 검증")
class RemainingRequesterRacePostgresIT {

    @Autowired
    private lateinit var api: PartnerApiFixture

    @Autowired
    private lateinit var dataSource: DataSource

    private val pool = Executors.newFixedThreadPool(REQUESTS)

    @AfterEach
    fun tearDown() {
        pool.shutdownNow()
    }

    @Test
    fun `정지가 먼저 줄을 서면 정지된 관리자가 보낸 파트너 계정 생성은 거절되고 계정이 없다`() = repeat(ROUNDS) { index ->
        val requester = api.admin()
        val agencyId = api.saveAgency()
        val loginId = api.newLoginId()

        val outcomes = sendAfterSuspension(requester) {
            api.send("POST", api.accountsPath(agencyId), requester.headers, api.accountBody(loginId))
        }

        val description = "${index + 1}회차 정지·계정 생성=$outcomes"
        assertThat(outcomes).describedAs(description).containsExactly(SUCCESS, REQUESTER_NOT_ACTIVE)
        assertThat(api.statusOf(requester.member.id)).describedAs(description).isEqualTo(MemberStatus.SUSPENDED)
        assertThat(api.existsLoginId(loginId)).describedAs(description).isFalse()
        assertThat(accountCountOf(agencyId)).describedAs(description).isZero()
    }

    @Test
    fun `정지가 먼저 줄을 서면 정지된 관리자가 보낸 역할 권한 할당은 거절되고 권한이 없다`() = repeat(ROUNDS) { index ->
        val requester = api.admin()
        val roleId = saveRole()

        val outcomes = sendAfterSuspension(requester) {
            val body = """{"permissionName":"${Permission.READ.name}"}"""
            api.send("POST", "/admin/authorization/roles/$roleId/permissions", requester.headers, body)
        }

        val description = "${index + 1}회차 정지·권한 할당=$outcomes"
        assertThat(outcomes).describedAs(description).containsExactly(SUCCESS, REQUESTER_NOT_ACTIVE)
        assertThat(api.statusOf(requester.member.id)).describedAs(description).isEqualTo(MemberStatus.SUSPENDED)
        assertThat(permissionCountOf(roleId)).describedAs(description).isZero()
    }

    @Test
    fun `두 최고 관리자가 서로를 동시에 강제 로그아웃해도 교착 없이 모두 성공한다`() = repeat(ROUNDS) { index ->
        val first = api.admin()
        val second = api.admin()

        val sent = whileLocked(listOf(first.member, second.member)) {
            listOf(
                submit { forceLogout(second.member, first) },
                submit { forceLogout(first.member, second) },
            ).also {
                await("두 강제 로그아웃이 모두 회원 행을 기다림") { blockedConnectionCount() >= REQUESTS }
            }
        }

        val outcomes = outcomesOf(sent)
        assertThat(outcomes).describedAs("${index + 1}회차 서로 강제 로그아웃=$outcomes").containsExactly(SUCCESS, SUCCESS)
    }

    /** 요청자 행만 잠근 채 정지와 [request]를 차례로 줄 세운 뒤 잠금을 풀고, "상태 코드" 결과를 보낸 순서로 돌려준다 */
    private fun sendAfterSuspension(requester: LoggedIn, request: () -> HttpResponse<String>): List<String> {
        val suspender = api.admin()
        val sent = whileLocked(listOf(requester.member)) {
            val suspension = submit { suspendMember(requester.member, suspender) }
            await("정지가 요청자 행을 기다림") { blockedConnectionCount() >= 1 }
            val later = submit(request)
            await("뒤에 온 요청이 정지 다음 차례로 요청자 행을 기다림") { blockedConnectionCount() >= REQUESTS }
            listOf(suspension, later)
        }

        return outcomesOf(sent)
    }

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

    private fun suspendMember(target: SavedMember, requester: LoggedIn): HttpResponse<String> =
        api.send("PUT", "/admin/members/${target.id}/suspend", requester.headers, """{"reason":"점검"}""")

    private fun forceLogout(target: SavedMember, requester: LoggedIn): HttpResponse<String> =
        api.send("POST", "/admin/members/${target.id}/logout", requester.headers)

    /** 아무 권한도 없는 역할을 만든다 */
    private fun saveRole(): UUID = api.inTransaction { RoleEntity.create("IT_${UUID.randomUUID().toString().take(8)}", "테스트 역할").id.value }

    private fun permissionCountOf(roleId: UUID): Long =
        api.inTransaction { RolePermissionEntity.find { RolePermissionTable.roleId eq roleId }.count() }

    private fun accountCountOf(agencyId: UUID): Long =
        api.inTransaction { SalesAgencyMemberTable.selectAll().where { SalesAgencyMemberTable.agencyId eq agencyId }.count() }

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

        const val DATABASE = "remaining_requester_race_it"
        const val ROUNDS = 10
        const val REQUESTS = 2
        const val TIMEOUT_SECONDS = 30L
        const val OVERLAP_WAIT_SECONDS = 10L
        const val POLL_MILLIS = 10L
        const val SUCCESS = "200 00000"
        const val REQUESTER_NOT_ACTIVE = "403 A0069"
    }
}
