package com.media.bus.app.security

import com.media.bus.app.web.BusAppContextTest
import com.media.bus.app.web.RedisAuditMockTestConfig
import com.media.bus.app.web.answerAsEmptyRedis
import com.media.bus.app.web.logIn
import com.media.bus.contract.entity.member.MemberType
import com.media.bus.contract.entity.member.Permission
import com.media.bus.contract.security.LoginSite
import com.media.bus.contract.security.MemberPrincipal
import com.media.bus.iam.admin.entity.CommissionRateHistoryTable
import com.media.bus.iam.admin.entity.ManagerCommissionTable
import com.media.bus.iam.audit.service.AuditLogService
import com.media.bus.iam.auth.entity.*
import com.media.bus.iam.member.entity.MemberEntity
import com.media.bus.iam.member.entity.MemberStatusHistoryEntity
import com.media.bus.iam.member.entity.MemberStatusHistoryTable
import com.media.bus.iam.member.entity.MemberTable
import com.media.bus.iam.member.entity.enumerated.MemberStatus
import io.mockk.Called
import io.mockk.clearMocks
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.assertj.core.api.Assertions.assertThat
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.SchemaUtils
import org.jetbrains.exposed.v1.jdbc.transactions.TransactionManager
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.EnumSource
import org.junit.jupiter.params.provider.ValueSource
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.beans.factory.annotation.Value
import org.springframework.context.annotation.Import
import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.data.redis.core.ValueOperations
import org.springframework.session.FindByIndexNameSessionRepository
import org.springframework.session.MapSession
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.util.*

/** 활성 최고 관리자가 한 명도 남지 않게 되는 변경을 거절하는지 실제 요청과 DB로 확인한다 */
@BusAppContextTest
@Import(RedisAuditMockTestConfig::class)
@DisplayName("최고 관리자 잠김 방지")
class AdminMasterLockoutSpecTest {

    @Autowired
    private lateinit var auditLogService: AuditLogService

    @Autowired
    private lateinit var redisTemplate: StringRedisTemplate

    @Autowired
    private lateinit var sessionRepository: FindByIndexNameSessionRepository<MapSession>

    @Autowired
    private lateinit var transactionManager: PlatformTransactionManager

    @Value("\${local.server.port}")
    private var port: Int = 0

    private val http = HttpClient.newHttpClient()

    private val valueOps = mockk<ValueOperations<String, String>>(relaxUnitFun = true)

    @BeforeEach
    fun setUp() {
        clearMocks(auditLogService, redisTemplate)
        redisTemplate.answerAsEmptyRedis()
        every { redisTemplate.opsForValue() } returns valueOps
        every { valueOps.get(any()) } returns null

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
            MemberType.entries.forEach(::role)
            grantPermissions()
            MemberRoleEntity.find { MemberRoleTable.roleId eq role(MemberType.ADMIN_MASTER).id }
                .toList()
                .forEach { it.member.status = MemberStatus.INACTIVE }
        }
    }

    @AfterEach
    fun tearDown() {
        inTransaction { grantPermissions() }
        clearMocks(auditLogService, redisTemplate)
        redisTemplate.answerAsEmptyRedis()
    }

    @Nested
    @DisplayName("본인 역할 변경")
    inner class OwnRole {

        @ParameterizedTest
        @ValueSource(booleans = [true, false])
        fun `최고 관리자가 본인의 역할을 바꾸면 A0065이고 역할과 로그인이 그대로다`(otherActiveMaster: Boolean) {
            val master = saveMember(MemberType.ADMIN_MASTER)
            if (otherActiveMaster) saveMember(MemberType.ADMIN_MASTER)
            val session = masterSession(master)

            val response = demote(master, session)

            assertRejected(response, 400, "A0065")
            assertThat(roleOf(master)).isEqualTo(MemberType.ADMIN_MASTER.name)
            assertLoggedIn(session)
        }
    }

    @Nested
    @DisplayName("역할의 권한 해제")
    inner class RolePermission {

        @Test
        fun `최고 관리자 역할의 관리 권한은 해제할 수 없다`() {
            val response = revoke(MemberType.ADMIN_MASTER, Permission.MANAGE)

            assertRejected(response, 400, "A0066")
            assertThat(hasPermission(MemberType.ADMIN_MASTER, Permission.MANAGE)).isTrue()
        }

        @Test
        fun `최고 관리자 역할의 다른 권한은 해제할 수 있다`() {
            val response = revoke(MemberType.ADMIN_MASTER, Permission.READ)

            assertStatus(200, response)
            assertThat(hasPermission(MemberType.ADMIN_MASTER, Permission.READ)).isFalse()
        }

        @Test
        fun `다른 역할의 관리 권한은 해제할 수 있다`() {
            val response = revoke(MemberType.ADMIN_DEVELOPER, Permission.MANAGE)

            assertStatus(200, response)
            assertThat(hasPermission(MemberType.ADMIN_DEVELOPER, Permission.MANAGE)).isFalse()
        }

        private fun revoke(type: MemberType, permission: Permission): HttpResponse<String> {
            val session = masterSession(saveMember(MemberType.ADMIN_MASTER))
            val roleId = inTransaction { role(type).id.value }

            return send("DELETE", "/admin/authorization/roles/$roleId/permissions/${permission.name}", session)
        }
    }

    @Nested
    @DisplayName("최고 관리자의 탈퇴")
    inner class Withdraw {

        @Test
        fun `마지막 활성 최고 관리자의 탈퇴는 A0067이고 상태와 로그인이 그대로이며 감사 기록을 요청하지 않는다`() =
            assertWithdrawRejected(saveMember(MemberType.ADMIN_MASTER))

        @ParameterizedTest
        @EnumSource(MemberStatus::class, names = ["ACTIVE"], mode = EnumSource.Mode.EXCLUDE)
        fun `다른 최고 관리자가 활성이 아니면 탈퇴는 A0067이다`(otherStatus: MemberStatus) {
            saveMember(MemberType.ADMIN_MASTER, otherStatus)

            assertWithdrawRejected(saveMember(MemberType.ADMIN_MASTER))
        }

        @Test
        fun `다른 활성 최고 관리자가 있으면 탈퇴할 수 있다`() {
            saveMember(MemberType.ADMIN_MASTER)
            val master = saveMember(MemberType.ADMIN_MASTER)

            val response = withdraw(masterSession(master))

            assertStatus(200, response)
            assertThat(statusOf(master)).isEqualTo(MemberStatus.WITHDRAWN)
        }

        private fun assertWithdrawRejected(master: UUID) {
            val session = masterSession(master)

            val response = withdraw(session)

            assertRejected(response, 409, "A0067")
            assertThat(statusOf(master)).isEqualTo(MemberStatus.ACTIVE)
            verify { auditLogService wasNot Called }
            assertLoggedIn(session)
        }
    }

    @Nested
    @DisplayName("최고 관리자의 비활성화")
    inner class Deactivate {

        @Test
        fun `마지막 활성 최고 관리자의 비활성화는 A0067이고 상태가 그대로이며 이력이 생기지 않는다`() =
            assertDeactivateRejected(saveMember(MemberType.ADMIN_MASTER))

        @ParameterizedTest
        @EnumSource(MemberStatus::class, names = ["ACTIVE"], mode = EnumSource.Mode.EXCLUDE)
        fun `다른 최고 관리자가 활성이 아니면 비활성화는 A0067이다`(otherStatus: MemberStatus) {
            saveMember(MemberType.ADMIN_MASTER, otherStatus)

            assertDeactivateRejected(saveMember(MemberType.ADMIN_MASTER))
        }

        @Test
        fun `다른 활성 최고 관리자가 있으면 비활성화할 수 있다`() {
            saveMember(MemberType.ADMIN_MASTER)
            val master = saveMember(MemberType.ADMIN_MASTER)

            val response = deactivate(master)

            assertStatus(200, response)
            assertThat(statusOf(master)).isEqualTo(MemberStatus.INACTIVE)
        }

        private fun assertDeactivateRejected(master: UUID) {
            val response = deactivate(master)

            assertRejected(response, 409, "A0067")
            assertThat(statusOf(master)).isEqualTo(MemberStatus.ACTIVE)
            assertThat(historyCountOf(master)).isZero()
        }

        private fun deactivate(master: UUID): HttpResponse<String> =
            send("POST", "/member/deactivate", masterSession(master), """{"reason":"잠시 쉼"}""")

        private fun historyCountOf(memberId: UUID): Long =
            inTransaction { MemberStatusHistoryEntity.find { MemberStatusHistoryTable.memberId eq memberId }.count() }
    }

    @Nested
    @DisplayName("다른 최고 관리자의 정지와 강등")
    inner class OtherMaster {

        @Test
        fun `이미 강등된 요청자가 마지막 활성 최고 관리자를 정지하면 A0067이고 상태와 역할이 그대로다`() {
            val target = saveMember(MemberType.ADMIN_MASTER)

            val response = suspendMember(target, demotedMasterSession())

            assertRejected(response, 409, "A0067")
            assertStillActiveMaster(target)
        }

        @Test
        fun `이미 강등된 요청자가 마지막 활성 최고 관리자를 강등하면 A0067이고 상태와 역할이 그대로다`() {
            val target = saveMember(MemberType.ADMIN_MASTER)

            val response = demote(target, demotedMasterSession())

            assertRejected(response, 409, "A0067")
            assertStillActiveMaster(target)
        }

        @Test
        fun `활성 최고 관리자는 다른 최고 관리자를 정지할 수 있다`() {
            val requester = saveMember(MemberType.ADMIN_MASTER)
            val target = saveMember(MemberType.ADMIN_MASTER)

            val response = suspendMember(target, masterSession(requester))

            assertStatus(200, response)
            assertThat(statusOf(target)).isEqualTo(MemberStatus.SUSPENDED)
        }

        @Test
        fun `활성 최고 관리자는 다른 최고 관리자를 강등할 수 있다`() {
            val requester = saveMember(MemberType.ADMIN_MASTER)
            val target = saveMember(MemberType.ADMIN_MASTER)

            val response = demote(target, masterSession(requester))

            assertStatus(200, response)
            assertThat(roleOf(target)).isEqualTo(MemberType.ADMIN_USER.name)
        }

        private fun demotedMasterSession(): Map<String, String> = masterSession(saveMember(MemberType.ADMIN_USER))

        private fun suspendMember(target: UUID, session: Map<String, String>): HttpResponse<String> =
            send("PUT", "/admin/members/$target/suspend", session, """{"reason":"점검"}""")

        private fun assertStillActiveMaster(memberId: UUID) {
            assertThat(statusOf(memberId)).isEqualTo(MemberStatus.ACTIVE)
            assertThat(roleOf(memberId)).isEqualTo(MemberType.ADMIN_MASTER.name)
        }
    }

    @Nested
    @DisplayName("활성 최고 관리자가 없을 때 다른 회원의 탈퇴")
    inner class OtherMembers {

        @ParameterizedTest
        @EnumSource(MemberType::class, names = ["MEMBER", "BUSINESS", "ADMIN_USER"])
        fun `최고 관리자가 아닌 회원은 탈퇴할 수 있다`(type: MemberType) = assertWithdrawn(saveMember(type), type)

        @Test
        fun `역할이 없는 회원도 탈퇴할 수 있다`() = assertWithdrawn(saveMember(null), MemberType.MEMBER)

        private fun assertWithdrawn(memberId: UUID, sessionType: MemberType) {
            val site = if (sessionType.isAdmin) LoginSite.ADMIN else LoginSite.USER
            val session = sessionRepository.logIn(MemberPrincipal(memberId, sessionType, true, emptySet(), site))

            val response = withdraw(session)

            assertStatus(200, response)
            assertThat(statusOf(memberId)).isEqualTo(MemberStatus.WITHDRAWN)
        }
    }

    /** 본인 확인을 마친 회원을 저장한다. 유형이 null이면 역할 행을 만들지 않는다 */
    private fun saveMember(type: MemberType?, status: MemberStatus = MemberStatus.ACTIVE): UUID {
        val id = inTransaction {
            val loginId = "lck_${UUID.randomUUID().toString().take(8)}"
            val member = MemberEntity.create(loginId, "encoded", "$loginId@example.com", "01012345678", null, "홍길동")
            member.status = status
            type?.let { MemberRoleEntity.create(member, role(it)) }
            member.id.value
        }
        every { valueOps.get("member-verify:$id") } returns "verified"

        return id
    }

    private fun masterSession(memberId: UUID): Map<String, String> = sessionRepository.logIn(
        MemberPrincipal(memberId, MemberType.ADMIN_MASTER, true, setOf(Permission.READ, Permission.MANAGE), LoginSite.ADMIN),
    )

    private fun demote(target: UUID, session: Map<String, String>): HttpResponse<String> =
        send("PUT", "/admin/authorization/members/$target/role", session, """{"roleName":"ADMIN_USER"}""")

    private fun withdraw(session: Map<String, String>): HttpResponse<String> = send("DELETE", "/member/withdraw", session)

    private fun statusOf(memberId: UUID): MemberStatus = inTransaction { MemberEntity[memberId].status }

    private fun roleOf(memberId: UUID): String =
        inTransaction { MemberRoleEntity.find { MemberRoleTable.memberId eq memberId }.single().role.name }

    private fun role(type: MemberType): RoleEntity =
        RoleEntity.find { RoleTable.name eq type.name }.firstOrNull() ?: RoleEntity.create(type.name, type.displayName)

    private fun grantPermissions() {
        grant(MemberType.ADMIN_MASTER, Permission.READ)
        grant(MemberType.ADMIN_MASTER, Permission.MANAGE)
        grant(MemberType.ADMIN_DEVELOPER, Permission.MANAGE)
    }

    private fun grant(type: MemberType, permission: Permission) {
        val entity = PermissionEntity.find { PermissionTable.name eq permission.name }.firstOrNull()
            ?: PermissionEntity.create(permission.name, permission.displayName)

        findGrant(role(type), entity) ?: RolePermissionEntity.create(role(type), entity)
    }

    private fun findGrant(role: RoleEntity, permission: PermissionEntity): RolePermissionEntity? = RolePermissionEntity
        .find { (RolePermissionTable.roleId eq role.id) and (RolePermissionTable.permissionId eq permission.id) }
        .firstOrNull()

    private fun hasPermission(type: MemberType, permission: Permission): Boolean = inTransaction {
        findGrant(role(type), PermissionEntity.find { PermissionTable.name eq permission.name }.single()) != null
    }

    private fun assertLoggedIn(session: Map<String, String>) = assertStatus(200, send("GET", "/auth/sessions", session))

    private fun assertRejected(
        response: HttpResponse<String>,
        status: Int,
        code: String,
    ) {
        assertStatus(status, response)
        assertThat(response.body()).contains("\"code\":\"$code\"")
    }

    private fun assertStatus(expected: Int, response: HttpResponse<String>) {
        assertThat(response.statusCode()).describedAs(response.body()).isEqualTo(expected)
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
}
