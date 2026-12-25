package com.media.bus.app.security

import com.media.bus.app.support.BulkheadProbe
import com.media.bus.app.support.awaitState
import com.media.bus.app.web.BusAppContextTest
import com.media.bus.app.web.RedisAuditMockTestConfig
import com.media.bus.app.web.answerAsEmptyRedis
import com.media.bus.app.web.logIn
import com.media.bus.app.web.siteHeader
import com.media.bus.contract.entity.member.MemberType
import com.media.bus.contract.security.LoginSite
import com.media.bus.contract.security.MemberPrincipal
import com.media.bus.iam.auth.entity.*
import com.media.bus.iam.member.entity.MemberEntity
import com.media.bus.iam.member.entity.MemberStatusHistoryTable
import com.media.bus.iam.member.entity.MemberTable
import com.media.bus.iam.member.entity.enumerated.MemberStatus
import com.media.bus.reservation.reservation.entity.ReservationTable
import io.github.resilience4j.bulkhead.BulkheadRegistry
import io.mockk.clearMocks
import io.mockk.every
import io.mockk.mockk
import org.assertj.core.api.Assertions.assertThat
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.SchemaUtils
import org.jetbrains.exposed.v1.jdbc.transactions.TransactionManager
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.beans.factory.annotation.Value
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Import
import org.springframework.context.annotation.Primary
import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.data.redis.core.ValueOperations
import org.springframework.security.crypto.password.PasswordEncoder
import org.springframework.session.FindByIndexNameSessionRepository
import org.springframework.session.MapSession
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionSynchronizationManager
import org.springframework.transaction.support.TransactionTemplate
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.util.*
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** 비밀번호 계산이 오래 걸려도 DB 자리를 잡지 않아 다른 API가 멈추지 않는지 확인한다 */
@BusAppContextTest
@Import(RedisAuditMockTestConfig::class, PasswordHashLoadTest.EncoderConfig::class)
@DisplayName("비밀번호 계산과 DB 자리")
class PasswordHashLoadTest {

    @TestConfiguration
    class EncoderConfig {

        @Bean
        @Primary
        fun gatedPasswordEncoder() = GatedPasswordEncoder()
    }

    /** 원할 때 멈춰 세울 수 있고, 트랜잭션 안에서 불렸는지 기억하는 가짜 비밀번호 인코더 */
    class GatedPasswordEncoder : PasswordEncoder {

        val calledInTransaction = ConcurrentLinkedQueue<Boolean>()

        @Volatile
        private var entered = CountDownLatch(0)

        @Volatile
        private var gate = CountDownLatch(0)

        override fun encode(rawPassword: CharSequence?): String = pass { hashOf("$rawPassword") }

        override fun matches(rawPassword: CharSequence?, encodedPassword: String?): Boolean =
            pass { encodedPassword == hashOf("$rawPassword") }

        fun hashOf(password: String) = "hash:$password"

        fun close() {
            entered = CountDownLatch(1)
            gate = CountDownLatch(1)
        }

        fun open() = gate.countDown()

        fun awaitCall() = assertThat(entered.await(5, TimeUnit.SECONDS)).isTrue()

        private fun <T> pass(result: () -> T): T {
            calledInTransaction += TransactionSynchronizationManager.isActualTransactionActive()
            entered.countDown()
            gate.await(20, TimeUnit.SECONDS)

            return result()
        }
    }

    @Autowired
    private lateinit var encoder: GatedPasswordEncoder

    @Autowired
    private lateinit var sessionRepository: FindByIndexNameSessionRepository<MapSession>

    @Autowired
    private lateinit var redisTemplate: StringRedisTemplate

    @Autowired
    private lateinit var transactionManager: PlatformTransactionManager

    @Autowired
    private lateinit var bulkheadRegistry: BulkheadRegistry

    @Value("\${local.server.port}")
    private var port: Int = 0

    private val http = HttpClient.newHttpClient()
    private val valueOps = mockk<ValueOperations<String, String>>(relaxUnitFun = true)

    private lateinit var loginId: String
    private lateinit var memberId: UUID

    @BeforeEach
    fun setUp() {
        clearMocks(redisTemplate)
        redisTemplate.answerAsEmptyRedis()
        every { redisTemplate.opsForValue() } returns valueOps
        every { valueOps.get(any()) } returns null
        loginId = "user_${UUID.randomUUID().toString().take(8)}"
        memberId = inTransaction {
            listOf("auth", "reservation").forEach { TransactionManager.current().exec("CREATE SCHEMA IF NOT EXISTS $it") }
            SchemaUtils.create(
                MemberTable,
                RoleTable,
                PermissionTable,
                MemberRoleTable,
                RolePermissionTable,
                MemberStatusHistoryTable,
                ReservationTable,
            )
            val member = MemberEntity.create(loginId, encoder.hashOf(PASSWORD), "$loginId@example.com", PHONE, null, "홍길동")
            val role = RoleEntity.find { RoleTable.name eq MemberType.MEMBER.name }.firstOrNull()
                ?: RoleEntity.create(MemberType.MEMBER.name, MemberType.MEMBER.displayName)
            MemberRoleEntity.create(member, role)
            member.id.value
        }
        encoder.calledInTransaction.clear()
    }

    @AfterEach
    fun tearDown() = encoder.open()

    @Test
    fun `로그인이 몰려 비밀번호 계산이 밀려도 예약 조회는 성공한다`() {
        val session = session()
        encoder.close()
        val logins = sendUntilHashesWait { List(30) { logInAsync() } }

        val response = send("GET", "/api/v1/reservation/me", headers = session)

        encoder.open()
        assertThat(response.statusCode()).isEqualTo(200)
        assertThat(logins.map { it.join().statusCode() }).isSubsetOf(200, 429).contains(200)
    }

    @Test
    fun `비밀번호를 다루는 API는 계산하는 동안 트랜잭션을 열지 않는다`() {
        val currentTicket = { inTransaction { "$memberId:${MemberEntity[memberId].passwordRevision}" } }
        every { valueOps.get("password-reset:token") } answers { currentTicket() }
        val session = session()

        val responses = listOf(
            logIn(),
            send("POST", "/api/v1/auth/verify", """{"password":"$PASSWORD"}""", session),
            send("POST", "/api/v1/auth/password/change", """{"currentPassword":"$PASSWORD","newPassword":"$NEW_PASSWORD"}""", session),
            send("POST", "/api/v1/auth/password-reset/confirm", """{"token":"token","newPassword":"$PASSWORD"}"""),
            send("POST", "/api/v1/auth/register", registration("new_$loginId", "new_$loginId@example.com")),
            changeStatus(MemberStatus.INACTIVE).let {
                send("POST", "/api/v1/auth/reactivate", credentials(), siteHeader(LoginSite.USER))
            },
        )

        assertThat(responses.map { it.statusCode() }).containsOnly(200)
        assertThat(encoder.calledInTransaction).hasSizeGreaterThanOrEqualTo(responses.size).containsOnly(false)
    }

    @Test
    fun `비밀번호를 계산하는 사이에 정지된 회원은 로그인되지 않는다`() {
        encoder.close()
        val login = logInAsync()
        encoder.awaitCall()

        changeStatus(MemberStatus.SUSPENDED)
        encoder.open()

        assertThat(login.join().statusCode()).isEqualTo(401)
        assertThat(login.join().body()).contains("\"code\":\"00253\"")
    }

    @Test
    fun `비밀번호를 계산하는 사이에 비밀번호가 바뀌면 이전 비밀번호로 로그인되지 않는다`() {
        encoder.close()
        val login = logInAsync()
        encoder.awaitCall()

        inTransaction { MemberEntity[memberId].changePassword(encoder.hashOf(NEW_PASSWORD)) }
        encoder.open()

        assertThat(login.join().statusCode()).isEqualTo(401)
    }

    @Test
    fun `없는 아이디도 비밀번호를 한 번 계산해 응답 시간으로 구분되지 않는다`() {
        val response = send("POST", "/api/v1/auth/login", credentials("no_such_member"), siteHeader(LoginSite.USER))

        assertThat(response.statusCode()).isEqualTo(401)
        assertThat(encoder.calledInTransaction).hasSize(1)
    }

    @Test
    fun `같은 아이디로 동시에 가입하면 나머지는 500이 아니라 409다`() {
        encoder.close()
        val newId = "new_$loginId"
        val registrations = sendUntilHashesWait {
            List(2) { sendAsync("POST", "/api/v1/auth/register", registration(newId, "$it$newId@example.com")) }
        }
        encoder.open()

        assertThat(registrations.map { it.join().statusCode() }).containsExactlyInAnyOrder(200, 409)
    }

    /** 요청을 보내고, [minLookups]건 이상이 첫 DB 조회를 마쳐 DB 자리를 돌려주었으며(나머지는 429) 하나는 비밀번호를 계산하고 다른 것은 그 자리를 기다릴 때까지 기다린다 */
    private fun <T> sendUntilHashesWait(minLookups: Int = 2, send: () -> List<T>): List<T> {
        val lookups = BulkheadProbe(bulkheadRegistry, "orderDatabase")
        val hashes = BulkheadProbe(bulkheadRegistry, "passwordHash")
        val sent = send()

        awaitState("계산 자리가 찬 채 나머지가 기다리는 상태", lookups, hashes) {
            lookups.decided == sent.size &&
                lookups.permitted >= minLookups &&
                lookups.idle &&
                hashes.full &&
                hashes.decided < lookups.permitted
        }
        encoder.awaitCall()

        return sent
    }

    private fun session(): Map<String, String> =
        sessionRepository.logIn(MemberPrincipal(memberId, MemberType.MEMBER, true, emptySet(), LoginSite.USER))

    private fun logIn(): HttpResponse<String> = logInAsync().join()

    private fun logInAsync() = sendAsync("POST", "/api/v1/auth/login", credentials(), siteHeader(LoginSite.USER))

    private fun credentials(id: String = loginId) = """{"loginId":"$id","password":"$PASSWORD"}"""

    private fun registration(id: String, email: String) =
        """{"memberName":"홍길동","loginId":"$id","password":"$PASSWORD","email":"$email","phoneNumber":"$PHONE","memberType":"MEMBER"}"""

    private fun changeStatus(status: MemberStatus) = inTransaction { MemberEntity[memberId].status = status }

    private fun send(
        method: String,
        path: String,
        body: String? = null,
        headers: Map<String, String> = emptyMap(),
    ): HttpResponse<String> = sendAsync(method, path, body, headers).join()

    private fun sendAsync(
        method: String,
        path: String,
        body: String? = null,
        headers: Map<String, String> = emptyMap(),
    ): CompletableFuture<HttpResponse<String>> {
        val publisher = body?.let { HttpRequest.BodyPublishers.ofString(it) } ?: HttpRequest.BodyPublishers.noBody()
        val request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:$port$path"))
            .header("Content-Type", "application/json")
            .method(method, publisher)
        headers.forEach { (name, value) -> request.header(name, value) }

        return http.sendAsync(request.build(), HttpResponse.BodyHandlers.ofString())
    }

    private fun <T : Any> inTransaction(block: () -> T): T = TransactionTemplate(transactionManager).execute { block() }

    private companion object {

        const val PASSWORD = "DummyPass123!"
        const val NEW_PASSWORD = "ChangedPass123!"
        const val PHONE = "01012345678"
    }
}
