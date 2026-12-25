package com.media.bus.app.security

import com.media.bus.app.web.BusAppContextTest
import com.media.bus.app.web.RedisAuditMockTestConfig
import com.media.bus.app.web.logIn
import com.media.bus.app.web.siteHeader
import com.media.bus.contract.entity.member.MemberType
import com.media.bus.contract.entity.member.Permission
import com.media.bus.contract.security.LoginSite
import com.media.bus.contract.security.MemberPrincipal
import com.media.bus.iam.admin.entity.CommissionRateHistoryTable
import com.media.bus.iam.admin.entity.ManagerCommissionTable
import com.media.bus.iam.auth.entity.*
import com.media.bus.iam.member.entity.MemberEntity
import com.media.bus.iam.member.entity.MemberTable
import com.media.bus.reservation.contract.entity.ContractDetailTable
import com.media.bus.reservation.contract.entity.ContractTable
import com.media.bus.reservation.reservation.entity.ReservationTable
import org.assertj.core.api.Assertions.assertThat
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.SchemaUtils
import org.jetbrains.exposed.v1.jdbc.transactions.TransactionManager
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.beans.factory.annotation.Value
import org.springframework.context.annotation.Import
import org.springframework.session.FindByIndexNameSessionRepository
import org.springframework.session.MapSession
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpRequest.BodyPublisher
import java.net.http.HttpRequest.BodyPublishers
import java.net.http.HttpResponse
import java.util.*

/** 지나치게 큰 본문·비밀번호·페이지 요청을 서버 오류 없이 거절하거나 줄이는지 실제 요청으로 확인한다 */
@BusAppContextTest
@Import(RedisAuditMockTestConfig::class)
@DisplayName("입력 상한")
class InputLimitTest {

    @Autowired
    private lateinit var sessionRepository: FindByIndexNameSessionRepository<MapSession>

    @Autowired
    private lateinit var transactionManager: PlatformTransactionManager

    @Autowired
    private lateinit var jsonMapper: JsonMapper

    @Value("\${local.server.port}")
    private var port: Int = 0

    private val http = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build()
    private val member = MemberPrincipal(UUID.randomUUID(), MemberType.MEMBER, true, emptySet(), LoginSite.USER)
    private val admin = MemberPrincipal(
        UUID.randomUUID(),
        MemberType.ADMIN_MASTER,
        true,
        setOf(Permission.READ, Permission.MANAGE),
        LoginSite.ADMIN,
    )

    @BeforeEach
    fun setUp() = TransactionTemplate(transactionManager).executeWithoutResult {
        listOf("auth", "reservation").forEach { TransactionManager.current().exec("CREATE SCHEMA IF NOT EXISTS $it") }
        SchemaUtils.create(
            MemberTable, RoleTable, PermissionTable, MemberRoleTable, RolePermissionTable, ManagerCommissionTable,
            CommissionRateHistoryTable, ReservationTable, ContractTable, ContractDetailTable,
        )
        listOf(MemberType.MEMBER, MemberType.ADMIN_USER).forEach(::role)
    }

    private fun role(type: MemberType): RoleEntity =
        RoleEntity.find { RoleTable.name eq type.name }.firstOrNull() ?: RoleEntity.create(type.name, type.displayName)

    @Nested
    @DisplayName("본문 크기")
    inner class BodySize {

        private fun login(body: BodyPublisher) = send("POST", "/api/v1/auth/login", body, siteHeader(LoginSite.USER))

        private fun chunked(body: String): BodyPublisher = BodyPublishers.ofInputStream { body.byteInputStream() }

        @Test
        fun `1MB를 넘으면 길이를 밝히든 나눠 보내든 413이다`() {
            val tooLarge = """{"loginId":"${"a".repeat(ONE_MB)}","password":"x"}"""

            listOf(BodyPublishers.ofString(tooLarge), chunked(tooLarge)).forEach {
                val response = login(it)

                assertThat(response.statusCode()).isEqualTo(413)
                assertThat(response.body()).contains("\"code\":\"00283\"")
            }
        }

        @Test
        fun `1MB 이하는 길이를 밝히든 나눠 보내든 받는다`() {
            val prefix = """{"loginId":"nobody","password":"x","ignored":""""
            val exactlyOneMb = prefix + "a".repeat(ONE_MB - prefix.length - 2) + "\"}"
            assertThat(exactlyOneMb).hasSize(ONE_MB)

            listOf(BodyPublishers.ofString(exactlyOneMb), chunked(exactlyOneMb)).forEach {
                assertThat(login(it).statusCode()).isEqualTo(401)
            }
        }
    }

    @Nested
    @DisplayName("글자 수")
    inner class FieldLength {

        @Test
        fun `비밀번호는 72자까지 가입되고 73자면 400이다`() {
            assertThat(register(password = password(72)).statusCode()).isEqualTo(200)
            assertThat(register(password = password(73)).statusCode()).isEqualTo(400)
        }

        @Test
        fun `DB 칸보다 긴 값으로 가입하면 500이 아니라 400이다`() {
            assertThat(register(email = "${"a".repeat(60)}@${"b".repeat(60)}.com").statusCode()).isEqualTo(400)
            assertThat(register(businessNumber = "1".repeat(21)).statusCode()).isEqualTo(400)
        }

        @Test
        fun `관리자를 만들 때도 비밀번호와 이름 길이를 검사한다`() {
            val requester = sessionRepository.logIn(admin.copy(id = saveMaster()))

            fun create(password: String = password(72), name: String = "관리자"): Int {
                val id = "adm_${UUID.randomUUID().toString().take(8)}"
                val body = """{"loginId":"$id","password":"$password","email":"$id@example.com",
                    "phoneNumber":"01012345678","memberType":"ADMIN_USER","memberName":"$name"}"""

                return send("POST", "/api/v1/admin/members", BodyPublishers.ofString(body), requester).statusCode()
            }

            assertThat(create()).isEqualTo(201)
            assertThat(create(password = password(73))).isEqualTo(400)
            assertThat(create(name = "가".repeat(11))).isEqualTo(400)
            assertThat(create(name = " ")).isEqualTo(400)
        }

        @ParameterizedTest
        @CsvSource(
            delimiter = '|',
            value = [
                """/login|{"loginId":"$LONG","password":"x"}""",
                """/login|{"loginId":"user","password":"$LONG"}""",
                """/verify|{"password":"$LONG"}""",
                """/password/change|{"currentPassword":"$LONG","newPassword":"NewPass123!"}""",
                """/password/change|{"currentPassword":"x","newPassword":"NewPass123!$LONG"}""",
                """/password-reset/request|{"loginId":"$LONG"}""",
                """/password-reset/request|{"email":"$LONG"}""",
                """/password-reset/verify|{"token":"$LONG"}""",
                """/password-reset/confirm|{"token":"x","newPassword":"NewPass123!$LONG"}""",
            ],
        )
        fun `인증 API에 너무 긴 값을 보내면 400이다`(path: String, body: String) {
            val response = send("POST", "/api/v1/auth$path", BodyPublishers.ofString(body), sessionRepository.logIn(member))

            assertThat(response.statusCode()).isEqualTo(400)
            assertThat(response.body()).contains("\"code\":\"00260\"")
        }

        private fun saveMaster(): UUID = TransactionTemplate(transactionManager).execute {
            val id = "mst_${UUID.randomUUID().toString().take(8)}"
            val master = MemberEntity.createAdmin(id, "encoded", "$id@example.com", "01012345678", "최고관리자")
            MemberRoleEntity.create(master, role(MemberType.ADMIN_MASTER))
            master.id.value
        }

        private fun password(length: Int) = "Pass1!".padEnd(length, 'a')

        private fun register(
            password: String = password(20),
            email: String = "${UUID.randomUUID()}@example.com",
            businessNumber: String = "123",
        ): HttpResponse<String> {
            val id = "user_${UUID.randomUUID().toString().take(8)}"
            val body = """{"memberName":"홍길동","loginId":"$id","password":"$password","email":"$email",
                "phoneNumber":"01012345678","memberType":"MEMBER","businessNumber":"$businessNumber"}"""

            return send("POST", "/api/v1/auth/register", BodyPublishers.ofString(body))
        }
    }

    @Nested
    @DisplayName("페이지")
    inner class Paging {

        @ParameterizedTest
        @CsvSource("/api/v1/reservation/me", "/api/v1/contract/me", "/api/v1/admin/members")
        fun `음수 페이지는 첫 페이지로, 큰 크기는 100건으로 줄이고 큰 페이지 번호도 오류가 아니다`(path: String) {
            saveMembers(100)

            val normalized = page("$path?page=-1&size=100000")
            assertThat(normalized.path("pageNum").asInt()).isZero()
            assertThat(normalized.path("pageRows").asInt()).isEqualTo(100)

            assertThat(page("$path?size=0").path("pageRows").asInt()).isEqualTo(1)
            assertThat(page("$path?page=${Int.MAX_VALUE}&size=100").path("items")).isEmpty()
        }

        @Test
        fun `관리자 회원 검색은 100건까지만 준다`() {
            saveMembers(101)

            assertThat(page("/api/v1/admin/members/search?keyword=bulk_")).hasSize(100)
        }

        /** 다른 테스트가 만든 역할 없는 회원이 첫 페이지에 섞이지 않게, 역할이 있는 회원을 가장 최근에 만든다. */
        private fun saveMembers(count: Int) = TransactionTemplate(transactionManager).executeWithoutResult {
            val role = role(MemberType.MEMBER)
            val prefix = "bulk_${UUID.randomUUID().toString().take(6)}"
            repeat(count) {
                val id = "${prefix}_$it"
                MemberRoleEntity.create(MemberEntity.create(id, "encoded", "$id@example.com", "01012345678", null, "홍길동"), role)
            }
        }

        private fun page(path: String): JsonNode {
            val principal = if (path.startsWith("/api/v1/admin")) admin else member
            val response = send("GET", path, BodyPublishers.noBody(), sessionRepository.logIn(principal))
            assertThat(response.statusCode()).describedAs(response.body()).isEqualTo(200)

            return jsonMapper.readTree(response.body()).path("data")
        }
    }

    private fun send(
        method: String,
        path: String,
        body: BodyPublisher,
        headers: Map<String, String> = emptyMap(),
    ): HttpResponse<String> {
        val request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:$port$path"))
            .header("Content-Type", "application/json")
            .method(method, body)
        headers.forEach { (name, value) -> request.header(name, value) }

        return http.send(request.build(), HttpResponse.BodyHandlers.ofString())
    }

    private companion object {

        const val ONE_MB = 1024 * 1024

        const val LONG = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"
    }
}
