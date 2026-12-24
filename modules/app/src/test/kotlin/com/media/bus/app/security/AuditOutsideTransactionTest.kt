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
import com.media.bus.iam.audit.AuditAction
import com.media.bus.iam.audit.service.AuditLogService
import com.media.bus.iam.auth.entity.*
import com.media.bus.iam.member.entity.MemberEntity
import com.media.bus.iam.member.entity.MemberStatusHistoryTable
import com.media.bus.iam.member.entity.MemberTable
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
import org.springframework.context.annotation.Import
import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.data.redis.core.ValueOperations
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

/** 감사 기록을 서비스의 트랜잭션이 끝나 DB 연결을 돌려준 뒤에 요청하는지 실제 요청으로 확인한다 */
@BusAppContextTest
@Import(RedisAuditMockTestConfig::class)
@DisplayName("감사 기록 시점")
class AuditOutsideTransactionTest {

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

    private val requests = mutableListOf<AuditRequest>()

    @BeforeEach
    fun setUp() {
        clearMocks(auditLogService, redisTemplate)
        redisTemplate.answerAsEmptyRedis()
        every { redisTemplate.opsForValue() } returns valueOps
        every { valueOps.get(any()) } returns "verified"
        every { auditLogService.success(any(), any(), any(), any(), any(), any()) } answers { record(arg(2)) }
        every { auditLogService.adminAction(any(), any(), any(), any(), *anyVararg()) } answers { record(arg(1)) }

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
        }
    }

    @AfterEach
    fun tearDown() {
        clearMocks(auditLogService, redisTemplate)
        redisTemplate.answerAsEmptyRedis()
    }

    @Test
    fun `관리자 작업은 트랜잭션이 끝난 뒤에 감사 기록을 요청한다`() {
        val session = adminSession(saveMember(MemberType.ADMIN_MASTER))
        val target = saveMember(MemberType.MEMBER)
        val roleId = inTransaction { role(MemberType.ADMIN_USER).id.value }
        val permission = inTransaction { PermissionEntity.create("P_${UUID.randomUUID().toString().take(8)}", "테스트 권한").name }
        val newAdmin = "adm_${UUID.randomUUID().toString().take(8)}"

        assertStatus(
            201,
            send(
                "POST",
                "/admin/members",
                session,
                """{"loginId":"$newAdmin","password":"InitialPass123!","email":"$newAdmin@example.com",
                "phoneNumber":"01012345678","memberType":"ADMIN_USER","memberName":"새관리자"}""",
            ),
        )
        assertStatus(200, send("PUT", "/admin/members/$target/suspend", session, """{"reason":"점검"}"""))
        assertStatus(200, send("PUT", "/admin/members/$target/unsuspend", session, """{"reason":"점검 완료"}"""))
        assertStatus(200, send("POST", "/admin/members/$target/logout", session))
        assertStatus(200, send("PUT", "/admin/authorization/members/$target/role", session, """{"roleName":"ADMIN_USER"}"""))
        assertStatus(201, send("POST", "/admin/authorization/roles/$roleId/permissions", session, """{"permissionName":"$permission"}"""))
        assertStatus(200, send("DELETE", "/admin/authorization/roles/$roleId/permissions/$permission", session))
        assertStatus(200, send("GET", "/admin/admins/search", session))
        assertStatus(200, send("GET", "/admin/users/search", session))

        assertThat(requests.map { it.action }).containsExactly(
            AuditAction.ADMIN_CREATE, AuditAction.MEMBER_SUSPEND, AuditAction.MEMBER_UNSUSPEND, AuditAction.MEMBER_FORCE_LOGOUT,
            AuditAction.ROLE_CHANGE, AuditAction.ROLE_PERMISSION_ASSIGN, AuditAction.ROLE_PERMISSION_REVOKE,
            AuditAction.MEMBER_SEARCH, AuditAction.MEMBER_SEARCH,
        )
        assertThat(requests).noneMatch { it.inTransaction }
    }

    @Test
    fun `회원 본인 작업은 트랜잭션이 끝난 뒤에 감사 기록을 요청한다`() {
        val session = memberSession(saveMember(MemberType.MEMBER))

        assertStatus(200, send("POST", "/member/modify", session, """{"phoneNumber":"01099998888"}"""))
        assertStatus(200, send("POST", "/member/deactivate", session, """{"reason":"잠시 쉼"}"""))
        assertStatus(200, send("DELETE", "/member/withdraw", memberSession(saveMember(MemberType.MEMBER))))

        assertThat(requests.map { it.action })
            .containsExactly(AuditAction.MEMBER_MODIFY, AuditAction.MEMBER_DEACTIVATE, AuditAction.MEMBER_WITHDRAW)
        assertThat(requests).noneMatch { it.inTransaction }
    }

    private fun record(action: String) {
        requests += AuditRequest(action, TransactionSynchronizationManager.isActualTransactionActive())
    }

    private fun saveMember(type: MemberType): UUID = inTransaction {
        val loginId = "usr_${UUID.randomUUID().toString().take(8)}"
        val member = MemberEntity.create(loginId, "encoded", "$loginId@example.com", "01012345678", null, "홍길동")
        MemberRoleEntity.create(member, role(type))
        member.id.value
    }

    private fun role(type: MemberType): RoleEntity =
        RoleEntity.find { RoleTable.name eq type.name }.firstOrNull() ?: RoleEntity.create(type.name, type.displayName)

    private fun adminSession(adminId: UUID): Map<String, String> = sessionRepository.logIn(
        MemberPrincipal(adminId, MemberType.ADMIN_MASTER, true, setOf(Permission.READ, Permission.MANAGE), LoginSite.ADMIN),
    )

    private fun memberSession(memberId: UUID): Map<String, String> =
        sessionRepository.logIn(MemberPrincipal(memberId, MemberType.MEMBER, true, emptySet(), LoginSite.USER))

    private fun assertStatus(expected: Int, response: HttpResponse<String>) =
        assertThat(response.statusCode()).describedAs(response.body()).isEqualTo(expected)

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

    /** 감사 기록을 요청한 작업과, 그때 트랜잭션이 열려 있었는지 */
    private data class AuditRequest(
        val action: String,
        val inTransaction: Boolean,
    )
}
