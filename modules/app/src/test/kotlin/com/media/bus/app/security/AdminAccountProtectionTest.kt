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
import com.media.bus.iam.member.entity.MemberStatusHistoryTable
import com.media.bus.iam.member.entity.MemberTable
import com.media.bus.iam.member.entity.enumerated.MemberStatus
import org.assertj.core.api.Assertions.assertThat
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.SchemaUtils
import org.jetbrains.exposed.v1.jdbc.transactions.TransactionManager
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.beans.factory.annotation.Value
import org.springframework.context.annotation.Import
import org.springframework.session.FindByIndexNameSessionRepository
import org.springframework.session.MapSession
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.util.*

/** 새 관리자의 초기 비밀번호 변경과, 탈취된 관리자 계정을 막는 기능을 실제 요청으로 확인한다 */
@BusAppContextTest
@Import(RedisAuditMockTestConfig::class)
@DisplayName("관리자 계정 보호")
class AdminAccountProtectionTest {

    @Autowired
    private lateinit var sessionRepository: FindByIndexNameSessionRepository<MapSession>

    @Autowired
    private lateinit var transactionManager: PlatformTransactionManager

    @Value("\${local.server.port}")
    private var port: Int = 0

    private val http = HttpClient.newHttpClient()

    @BeforeEach
    fun setUp() {
        inTransaction {
            TransactionManager.current().exec("CREATE SCHEMA IF NOT EXISTS auth")
            SchemaUtils.create(
                MemberTable,
                RoleTable,
                PermissionTable,
                MemberRoleTable,
                RolePermissionTable,
                MemberStatusHistoryTable,
                ManagerCommissionTable,
                CommissionRateHistoryTable,
            )
            grant(MemberType.ADMIN_USER, Permission.READ)
            grant(MemberType.ADMIN_MASTER, Permission.MANAGE)
        }
    }

    @Nested
    @DisplayName("초기 비밀번호")
    inner class InitialPassword {

        private val loginId = "adm_${UUID.randomUUID().toString().take(8)}"

        @BeforeEach
        fun createAdmin() {
            val body = """{"loginId":"$loginId","password":"$INITIAL","email":"$loginId@example.com",
                "phoneNumber":"01012345678","memberType":"ADMIN_USER","memberName":"새관리자"}"""
            assertThat(send("POST", "/admin/members", session(saveMaster()), body).statusCode()).isEqualTo(201)
        }

        @Test
        fun `새 관리자는 비밀번호를 바꾸기 전에는 관리자 API를 쓸 수 없다`() {
            val session = logIn(INITIAL)

            val blocked = listOf(
                send("GET", "/admin/users/search", session),
                send("GET", "/auth/sessions", session),
                send("POST", "/auth/verify", session, """{"password":"$INITIAL"}"""),
            )

            assertThat(blocked.map { it.statusCode() }).containsOnly(403)
            assertThat(blocked).allMatch { it.body().contains("\"code\":\"A0034\"") }
        }

        @Test
        fun `내 정보를 보고 로그아웃할 수는 있다`() {
            val session = logIn(INITIAL)

            assertThat(send("GET", "/member/me", session).statusCode()).isEqualTo(200)
            assertThat(send("POST", "/auth/admin/logout", session).statusCode()).isEqualTo(200)
        }

        @Test
        fun `비밀번호를 바꾸고 다시 로그인하면 쓸 수 있다`() {
            val session = logIn(INITIAL)

            val changed = send("POST", "/auth/password/change", session, """{"currentPassword":"$INITIAL","newPassword":"$CHANGED"}""")

            assertThat(changed.statusCode()).isEqualTo(200)
            assertThat(send("GET", "/admin/users/search", session).statusCode()).isEqualTo(401)
            assertThat(send("GET", "/admin/users/search", logIn(CHANGED)).statusCode()).isEqualTo(200)
        }

        @Test
        fun `같은 비밀번호로는 바꿀 수 없다`() {
            val session = logIn(INITIAL)

            val changed = send("POST", "/auth/password/change", session, """{"currentPassword":"$INITIAL","newPassword":"$INITIAL"}""")

            assertThat(changed.statusCode()).isEqualTo(400)
            assertThat(send("GET", "/admin/users/search", session).statusCode()).isEqualTo(403)
        }

        private fun logIn(password: String): Map<String, String> {
            val body = """{"loginId":"$loginId","password":"$password"}"""
            val response = send("POST", "/auth/admin/login", siteHeader(LoginSite.ADMIN), body)
            assertThat(response.statusCode()).isEqualTo(200)
            val cookie = response.headers().firstValue("Set-Cookie").orElseThrow().substringBefore(';')

            return siteHeader(LoginSite.ADMIN) + ("Cookie" to cookie)
        }
    }

    @Nested
    @DisplayName("탈취된 계정")
    inner class HijackedAccount {

        private val master = saveMasterLater()
        private val hijacked = saveMasterLater()

        @Test
        fun `최고 관리자도 다른 최고 관리자가 정지하면 바로 로그아웃된다`() {
            val hijackedSession = session(hijacked.value)

            val response = send("PUT", "/admin/members/${hijacked.value}/suspend", session(master.value), """{"reason":"계정 탈취 의심"}""")

            assertThat(response.statusCode()).isEqualTo(200)
            assertThat(statusOf(hijacked.value)).isEqualTo(MemberStatus.SUSPENDED)
            assertThat(send("GET", "/auth/sessions", hijackedSession).statusCode()).isEqualTo(401)
        }

        @Test
        fun `자기 자신은 정지할 수 없다`() {
            val response = send("PUT", "/admin/members/${master.value}/suspend", session(master.value), """{"reason":"실수"}""")

            assertThat(response.statusCode()).isEqualTo(400)
            assertThat(statusOf(master.value)).isEqualTo(MemberStatus.ACTIVE)
        }

        @Test
        fun `강제 로그아웃하면 모든 기기에서 끊기고 계정은 그대로다`() {
            val sessions = List(2) { session(hijacked.value) }

            val response = send("POST", "/admin/members/${hijacked.value}/logout", session(master.value))

            assertThat(response.statusCode()).isEqualTo(200)
            assertThat(sessions.map { send("GET", "/auth/sessions", it).statusCode() }).containsOnly(401)
            assertThat(statusOf(hijacked.value)).isEqualTo(MemberStatus.ACTIVE)
        }

        @Test
        fun `없는 회원을 강제 로그아웃하면 404다`() {
            assertThat(send("POST", "/admin/members/${UUID.randomUUID()}/logout", session(master.value)).statusCode()).isEqualTo(404)
        }

        @Test
        fun `최고 관리자가 아니면 강제 로그아웃할 수 없다`() {
            val admin = MemberPrincipal(UUID.randomUUID(), MemberType.ADMIN_USER, true, setOf(Permission.WRITE), LoginSite.ADMIN)

            val response = send("POST", "/admin/members/${hijacked.value}/logout", sessionRepository.logIn(admin))

            assertThat(response.statusCode()).isEqualTo(403)
        }

        private fun saveMasterLater() = lazy { saveMaster() }
    }

    private fun saveMaster(): UUID = inTransaction {
        val id = "mst_${UUID.randomUUID().toString().take(8)}"
        val member = MemberEntity.create(id, "encoded", "$id@example.com", "01012345678", null, "최고관리자")
        MemberRoleEntity.create(member, RoleEntity.find { RoleTable.name eq MemberType.ADMIN_MASTER.name }.single())
        member.id.value
    }

    private fun session(masterId: UUID): Map<String, String> =
        sessionRepository.logIn(MemberPrincipal(masterId, MemberType.ADMIN_MASTER, true, setOf(Permission.MANAGE), LoginSite.ADMIN))

    private fun statusOf(id: UUID): MemberStatus = inTransaction { MemberEntity[id].status }

    private fun grant(type: MemberType, permission: Permission) {
        val role = RoleEntity.find { RoleTable.name eq type.name }.firstOrNull() ?: RoleEntity.create(type.name, type.displayName)
        val entity = PermissionEntity.find { PermissionTable.name eq permission.name }.firstOrNull()
            ?: PermissionEntity.create(permission.name, permission.displayName)
        RolePermissionEntity
            .find { (RolePermissionTable.roleId eq role.id) and (RolePermissionTable.permissionId eq entity.id) }
            .firstOrNull() ?: RolePermissionEntity.create(role, entity)
    }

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

    private companion object {

        const val INITIAL = "InitialPass123!"
        const val CHANGED = "ChangedPass123!"
    }
}
