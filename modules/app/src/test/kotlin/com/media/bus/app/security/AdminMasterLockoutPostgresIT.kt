package com.media.bus.app.security

import com.media.bus.app.web.BusAppContextTest
import com.media.bus.app.web.RedisAuditMockTestConfig
import com.media.bus.app.web.answerAsEmptyRedis
import com.media.bus.app.web.logIn
import com.media.bus.contract.entity.member.MemberType
import com.media.bus.contract.entity.member.Permission
import com.media.bus.contract.security.LoginSite
import com.media.bus.contract.security.MemberPrincipal
import com.media.bus.iam.auth.entity.MemberRoleEntity
import com.media.bus.iam.auth.entity.MemberRoleTable
import com.media.bus.iam.auth.entity.RoleEntity
import com.media.bus.iam.auth.entity.RoleTable
import com.media.bus.iam.member.entity.MemberEntity
import com.media.bus.iam.member.entity.enumerated.MemberStatus
import io.mockk.every
import io.mockk.mockk
import org.assertj.core.api.Assertions.assertThat
import org.jetbrains.exposed.v1.core.eq
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.beans.factory.annotation.Value
import org.springframework.boot.test.util.TestPropertyValues
import org.springframework.context.ApplicationContextInitializer
import org.springframework.context.ConfigurableApplicationContext
import org.springframework.context.annotation.Import
import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.data.redis.core.ValueOperations
import org.springframework.session.FindByIndexNameSessionRepository
import org.springframework.session.MapSession
import org.springframework.test.context.ContextConfiguration
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.sql.DriverManager
import java.time.Duration
import java.util.*
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import javax.sql.DataSource

/** 활성 최고 관리자 두 명의 동시 요청 뒤에도 한 명이 남는지 실제 PostgreSQL로 확인한다(기본 비활성). 테스트 DB(admin_master_lockout_it)를 지우고 다시 만든다 */
@EnabledIfEnvironmentVariable(named = "RESERVATION_IT_JDBC_URL", matches = ".+")
@BusAppContextTest
@ContextConfiguration(initializers = [AdminMasterLockoutPostgresIT.PostgresInitializer::class])
@Import(RedisAuditMockTestConfig::class)
@DisplayName("최고 관리자 잠김 방지 PostgreSQL 검증")
class AdminMasterLockoutPostgresIT {

    @Autowired
    private lateinit var redisTemplate: StringRedisTemplate

    @Autowired
    private lateinit var sessionRepository: FindByIndexNameSessionRepository<MapSession>

    @Autowired
    private lateinit var transactionManager: PlatformTransactionManager

    @Autowired
    private lateinit var dataSource: DataSource

    @Value("\${local.server.port}")
    private var port: Int = 0

    private val http = HttpClient.newHttpClient()

    private val pool = Executors.newFixedThreadPool(2)

    private val valueOps = mockk<ValueOperations<String, String>>(relaxUnitFun = true)

    @BeforeEach
    fun setUp() {
        redisTemplate.answerAsEmptyRedis()
        every { redisTemplate.opsForValue() } returns valueOps
        every { valueOps.get(any()) } returns null
    }

    @AfterEach
    fun tearDown() {
        pool.shutdownNow()
    }

    @Test
    fun `두 최고 관리자가 서로를 동시에 강등하면 하나만 성공하고 한 명이 남는다`() =
        assertOnlyOneSucceeds(setOf(LAST_MASTER, LOGGED_OUT)) { first, second ->
            sendTogether({ demote(second, first) }, { demote(first, second) })
        }

    @Test
    fun `두 최고 관리자가 서로를 동시에 정지하면 하나만 성공하고 한 명이 남는다`() =
        assertOnlyOneSucceeds(setOf(REQUESTER_NOT_ACTIVE, LOGGED_OUT)) { first, second ->
            sendTogether({ suspendMember(second, first) }, { suspendMember(first, second) })
        }

    @Test
    fun `두 최고 관리자가 동시에 탈퇴하면 하나만 성공하고 한 명이 남는다`() =
        assertOnlyOneSucceeds(setOf(LAST_MASTER)) { first, second ->
            sendTogether({ withdraw(first) }, { withdraw(second) })
        }

    @Test
    fun `최고 관리자가 상대를 강등하는 동시에 본인이 탈퇴하면 하나만 성공하고 한 명이 남는다`() =
        assertOnlyOneSucceeds(setOf(LAST_MASTER, LOGGED_OUT, REQUESTER_NOT_ACTIVE)) { first, second ->
            sendTogether({ demote(second, first) }, { withdraw(first) })
        }

    /** 매 회차마다 활성 최고 관리자를 새로 만든 두 명으로 맞춘 뒤, 동시에 보낸 요청 중 하나만 성공하고 한 명이 남는지 확인한다 */
    private fun assertOnlyOneSucceeds(losses: Set<String>, race: (Master, Master) -> List<String>) = repeat(ROUNDS) { index ->
        deactivateMasters()
        val first = saveMaster()
        val second = saveMaster()
        assertThat(activeMasterCount()).isEqualTo(2)

        val outcomes = race(first, second)

        val description = "${index + 1}회차 $outcomes"
        assertThat(activeMasterCount()).describedAs(description).isEqualTo(1)
        assertThat(outcomes.filter { it == SUCCESS }).describedAs(description).hasSize(1)
        assertThat(outcomes.single { it != SUCCESS }).describedAs(description).isIn(losses)
    }

    /** 최고 관리자 역할 행을 잠근 채 요청을 모두 보내고, 전부 DB 잠금을 기다리는 것을 확인한 뒤 풀어 결과를 "상태 코드" 문자열로 돌려준다 */
    private fun sendTogether(vararg requests: () -> HttpResponse<String>): List<String> {
        val sent = dataSource.connection.use { holder ->
            holder.autoCommit = false

            try {
                holder.createStatement().use { it.execute("SELECT id FROM auth.role WHERE name = 'ADMIN_MASTER' FOR UPDATE") }
                requests.map { pool.submit(Callable { it() }) }.also { awaitBlocked(it.size) }
            } finally {
                holder.rollback()
            }
        }

        return sent.map { outcomeOf(it.get(TIMEOUT_SECONDS, TimeUnit.SECONDS)) }
    }

    /** 요청 [count]개가 모두 DB 잠금을 기다릴 때까지 기다린다. 제한 시간 안에 되지 않으면 요청이 겹치지 않은 것이므로 실패한다 */
    private fun awaitBlocked(count: Int) {
        val deadline = System.nanoTime() + Duration.ofSeconds(OVERLAP_WAIT_SECONDS).toNanos()
        var blocked = blockedConnectionCount()

        while (blocked < count && System.nanoTime() < deadline) {
            Thread.sleep(POLL_MILLIS)
            blocked = blockedConnectionCount()
        }

        assertThat(blocked).describedAs("DB 잠금을 기다리는 요청 수").isGreaterThanOrEqualTo(count)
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

    private fun outcomeOf(response: HttpResponse<String>): String =
        if (response.statusCode() == 200) SUCCESS else "${response.statusCode()} ${CODE.find(response.body())?.groupValues?.get(1)}"

    private fun demote(target: Master, requester: Master): HttpResponse<String> =
        send("PUT", "/admin/authorization/members/${target.id}/role", requester.session, """{"roleName":"ADMIN_USER"}""")

    private fun suspendMember(target: Master, requester: Master): HttpResponse<String> =
        send("PUT", "/admin/members/${target.id}/suspend", requester.session, """{"reason":"점검"}""")

    private fun withdraw(master: Master): HttpResponse<String> = send("DELETE", "/member/withdraw", master.session)

    private fun saveMaster(): Master {
        val id = inTransaction {
            val loginId = "lck_${UUID.randomUUID().toString().take(8)}"
            val member = MemberEntity.create(loginId, "encoded", "$loginId@example.com", "01012345678", null, "최고관리자")
            MemberRoleEntity.create(member, masterRole())
            member.id.value
        }
        every { valueOps.get("member-verify:$id") } returns "verified"
        val principal = MemberPrincipal(id, MemberType.ADMIN_MASTER, true, setOf(Permission.READ, Permission.MANAGE), LoginSite.ADMIN)

        return Master(id, sessionRepository.logIn(principal))
    }

    private fun deactivateMasters() = inTransaction { masters().forEach { it.status = MemberStatus.INACTIVE } }

    private fun activeMasterCount(): Int = inTransaction { masters().count { it.status == MemberStatus.ACTIVE } }

    private fun masters(): List<MemberEntity> =
        MemberRoleEntity.find { MemberRoleTable.roleId eq masterRole().id }.toList().map { it.member }

    private fun masterRole(): RoleEntity = RoleEntity.find { RoleTable.name eq MemberType.ADMIN_MASTER.name }.single()

    private fun send(
        method: String,
        path: String,
        headers: Map<String, String>,
        body: String? = null,
    ): HttpResponse<String> {
        val publisher = body?.let { HttpRequest.BodyPublishers.ofString(it) } ?: HttpRequest.BodyPublishers.noBody()
        val request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:$port/api/v1$path"))
            .header("Content-Type", "application/json")
            .method(method, publisher)
        headers.forEach { (name, value) -> request.header(name, value) }

        return http.send(request.build(), HttpResponse.BodyHandlers.ofString())
    }

    private fun <T : Any> inTransaction(block: () -> T): T = TransactionTemplate(transactionManager).execute { block() }

    /** 저장한 최고 관리자와 그 로그인 헤더 */
    private data class Master(
        val id: UUID,
        val session: Map<String, String>,
    )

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

        const val DATABASE = "admin_master_lockout_it"
        const val ROUNDS = 20
        const val TIMEOUT_SECONDS = 30L
        const val OVERLAP_WAIT_SECONDS = 10L
        const val POLL_MILLIS = 10L
        const val SUCCESS = "200"
        const val LAST_MASTER = "409 A0067"
        const val LOGGED_OUT = "401 A0031"
        const val REQUESTER_NOT_ACTIVE = "403 A0069"
        val CODE = Regex("\"code\":\"(\\w+)\"")
    }
}
