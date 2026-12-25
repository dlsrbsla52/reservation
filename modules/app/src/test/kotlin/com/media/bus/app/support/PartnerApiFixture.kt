package com.media.bus.app.support

import com.media.bus.app.web.logIn
import com.media.bus.app.web.siteHeader
import com.media.bus.contract.entity.member.MemberType
import com.media.bus.contract.entity.member.Permission
import com.media.bus.contract.security.LoginSite
import com.media.bus.contract.security.MemberPrincipal
import com.media.bus.iam.audit.entity.AuditLogTable
import com.media.bus.iam.audit.entity.enumerated.AuditActorType
import com.media.bus.iam.audit.entity.enumerated.AuditResult
import com.media.bus.iam.auth.entity.*
import com.media.bus.iam.member.entity.MemberEntity
import com.media.bus.iam.member.entity.MemberStatusHistoryTable
import com.media.bus.iam.member.entity.MemberTable
import com.media.bus.iam.member.entity.enumerated.MemberStatus
import com.media.bus.iam.sales.entity.enums.SalesAgencyStatus
import org.assertj.core.api.Assertions.assertThat
import org.jetbrains.exposed.v1.core.Op
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.SchemaUtils
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.springframework.core.env.Environment
import org.springframework.security.crypto.password.PasswordEncoder
import org.springframework.session.FindByIndexNameSessionRepository
import org.springframework.session.MapSession
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Instant
import java.util.*

/** 파트너 계정 테스트가 함께 쓰는 준비 데이터와 HTTP 요청. 회사와 계정은 관리자 API로 만든다 */
class PartnerApiFixture(
    private val environment: Environment,
    private val transactionManager: PlatformTransactionManager,
    private val sessionRepository: FindByIndexNameSessionRepository<MapSession>,
    private val passwordEncoder: PasswordEncoder,
    private val jsonMapper: JsonMapper,
) {

    private val http = HttpClient.newHttpClient()
    private val encodedPassword by lazy { checkNotNull(passwordEncoder.encode(PASSWORD)) }

    /** 테이블과 역할을 준비한다. 권한은 운영 changelog와 같게 파트너에게 READ·WRITE만 준다 */
    fun prepareTables() {
        inTransaction {
            createAdminTestTables()
            SchemaUtils.create(MemberStatusHistoryTable)
            MemberType.entries.forEach(::role)
            grant(MemberType.PARTNER, Permission.READ, Permission.WRITE)
            grant(MemberType.ADMIN_USER, Permission.READ)
            grant(MemberType.ADMIN_MASTER, Permission.MANAGE)
            grant(MemberType.ADMIN_DEVELOPER, Permission.MANAGE)
        }
    }

    /** 비밀번호가 [PASSWORD]인 회원을 DB에 직접 만든다. 회사에 연결하지 않으므로 파트너는 연결 없는 계정이 된다 */
    fun saveMember(type: MemberType, passwordChangeRequired: Boolean = false): SavedMember = inTransaction {
        val loginId = newLoginId()
        val email = emailOf(loginId)
        val member = MemberEntity.createAdmin(loginId, encodedPassword, email, PHONE_NUMBER, MEMBER_NAME)
        member.passwordChangeRequired = passwordChangeRequired
        MemberRoleEntity.create(member, role(type))
        SavedMember(member.id.value, loginId, email, PASSWORD)
    }

    /** 관리자를 만들고 모든 권한이 있는 관리자 사이트 세션을 돌려준다 */
    fun admin(type: MemberType = MemberType.ADMIN_MASTER): LoggedIn = loggedIn(saveMember(type), type, LoginSite.ADMIN)

    /** 이미 있는 회원의 세션을 로그인 절차 없이 만든다. checkedAt이 오래됐으면 다음 요청에서 DB를 다시 확인한다 */
    fun loggedIn(
        member: SavedMember,
        type: MemberType,
        site: LoginSite,
        permissions: Set<Permission> = Permission.entries.toSet(),
        checkedAt: Instant = Instant.now(),
    ): LoggedIn {
        val revision = inTransaction { MemberEntity[member.id].passwordRevision }
        val principal = MemberPrincipal(member.id, type, true, permissions, site, passwordRevision = revision)

        return LoggedIn(member, sessionRepository.logIn(principal, checkedAt))
    }

    fun saveAgency(): UUID {
        val response = send("POST", "/admin/sales/agency", admin().headers, """{"name":"${newAgencyName()}"}""")
        assertSuccess(response)

        return UUID.fromString(data(response).path("id").asString())
    }

    /** 회사 이름과 거래 상태를 관리자 API로 바꾼다 */
    fun changeAgency(agencyId: UUID, status: SalesAgencyStatus) = assertSuccess(
        send("PUT", "/admin/sales/agency/$agencyId", admin().headers, """{"name":"${newAgencyName()}","status":"$status"}"""),
    )

    /** 계정 만들기 API로 첫 비밀번호가 [PASSWORD]인 파트너 계정을 만든다 */
    fun createPartner(
        agencyId: UUID = saveAgency(),
        admin: LoggedIn = admin(),
        memberName: String = MEMBER_NAME,
    ): SavedMember {
        val loginId = newLoginId()
        val response = send("POST", accountsPath(agencyId), admin.headers, accountBody(loginId, memberName = memberName))
        assertSuccess(response)

        return SavedMember(UUID.fromString(data(response).path("memberId").asString()), loginId, emailOf(loginId), PASSWORD)
    }

    /** 첫 비밀번호를 바꾼 뒤 [CHANGED_PASSWORD]로 다시 로그인한 파트너를 돌려준다 */
    fun readyPartner(agencyId: UUID = saveAgency(), memberName: String = MEMBER_NAME): LoggedIn {
        val partner = createPartner(agencyId, memberName = memberName)
        assertSuccess(changePassword(logInAsAdminSite(partner), partner.password, CHANGED_PASSWORD))
        val changed = partner.copy(password = CHANGED_PASSWORD)

        return LoggedIn(changed, logInAsAdminSite(changed))
    }

    fun changePassword(
        headers: Map<String, String>,
        current: String,
        new: String,
    ): HttpResponse<String> =
        send("POST", "/auth/password/change", headers, """{"currentPassword":"$current","newPassword":"$new"}""")

    /** 로그인 API로 관리자 사이트에 로그인하고 다음 요청에 붙일 헤더를 돌려준다 */
    fun logInAsAdminSite(member: SavedMember): Map<String, String> {
        val response = requestLogIn(member.loginId, member.password)
        assertSuccess(response)
        val cookie = response.headers().firstValue("Set-Cookie").orElseThrow().substringBefore(';')

        return siteHeader(LoginSite.ADMIN) + ("Cookie" to cookie)
    }

    fun requestLogIn(
        loginId: String,
        password: String,
        site: LoginSite = LoginSite.ADMIN,
    ): HttpResponse<String> {
        val path = if (site == LoginSite.ADMIN) "/auth/admin/login" else "/auth/login"

        return send("POST", path, siteHeader(site), """{"loginId":"$loginId","password":"$password"}""")
    }

    fun accountsPath(agencyId: UUID): String = "/admin/sales/agency/$agencyId/accounts"

    fun accountBody(
        loginId: String,
        email: String = emailOf(loginId),
        password: String = PASSWORD,
        phoneNumber: String = PHONE_NUMBER,
        memberName: String = MEMBER_NAME,
    ): String =
        """{"loginId":"$loginId","password":"$password","email":"$email","phoneNumber":"$phoneNumber","memberName":"$memberName"}"""

    fun newLoginId(): String = "ptn_${UUID.randomUUID().toString().replace("-", "").take(12)}"

    fun emailOf(loginId: String): String = "$loginId@example.com"

    fun statusOf(memberId: UUID): MemberStatus = inTransaction { MemberEntity[memberId].status }

    fun roleOf(memberId: UUID): String = inTransaction { MemberRoleEntity.find { MemberRoleTable.memberId eq memberId }.single().role.name }

    fun existsLoginId(loginId: String): Boolean = inTransaction { !MemberEntity.find { MemberTable.loginId eq loginId }.empty() }

    fun auditRows(condition: () -> Op<Boolean>): List<AuditRow> = inTransaction {
        AuditLogTable.selectAll().where { condition() }.orderBy(AuditLogTable.id).map {
            AuditRow(
                it[AuditLogTable.actorId],
                it[AuditLogTable.actorType],
                it[AuditLogTable.action],
                it[AuditLogTable.targetId],
                it[AuditLogTable.result],
                it[AuditLogTable.detail].orEmpty(),
            )
        }
    }

    /** 로그인이 살아 있는지 두 사이트가 함께 쓰는 내 정보 API로 확인한다 */
    fun assertLoggedIn(headers: Map<String, String>) = assertSuccess(send("GET", "/member/me", headers))

    fun assertLoggedOut(headers: Map<String, String>) = assertRejected(send("GET", "/member/me", headers), 401, "A0031")

    fun assertSuccess(response: HttpResponse<String>) {
        assertThat(response.statusCode()).describedAs(describe(response)).isBetween(200, 299)
        assertThat(code(response)).describedAs(describe(response)).isEqualTo("00000")
    }

    fun assertRejected(
        response: HttpResponse<String>,
        status: Int,
        code: String,
    ) {
        assertThat(response.statusCode() to code(response)).describedAs(describe(response)).isEqualTo(status to code)
    }

    fun json(text: String): JsonNode = jsonMapper.readTree(text)

    fun data(response: HttpResponse<String>): JsonNode = json(response.body()).path("data")

    fun code(response: HttpResponse<String>): String = textOf(response, "code")

    fun message(response: HttpResponse<String>): String = textOf(response, "message")

    /** `/api/v1` 아래 경로로 요청을 보낸다 */
    fun send(
        method: String,
        path: String,
        headers: Map<String, String>,
        body: String? = null,
    ): HttpResponse<String> {
        val port = environment.getRequiredProperty("local.server.port")
        val publisher = body?.let { HttpRequest.BodyPublishers.ofString(it) } ?: HttpRequest.BodyPublishers.noBody()
        val request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:$port/api/v1$path"))
            .header("Content-Type", "application/json")
            .method(method, publisher)
        headers.forEach { (name, value) -> request.header(name, value) }

        return http.send(request.build(), HttpResponse.BodyHandlers.ofString())
    }

    fun <T : Any> inTransaction(block: () -> T): T = TransactionTemplate(transactionManager).execute { block() }

    private fun textOf(response: HttpResponse<String>, name: String): String =
        if (response.body().startsWith("{")) json(response.body()).path(name).asString() else ""

    private fun describe(response: HttpResponse<String>): String =
        "${response.request().method()} ${response.uri().path} -> ${response.statusCode()} ${response.body()}"

    private fun newAgencyName(): String = "테스트파트너-${UUID.randomUUID()}"

    private fun role(type: MemberType): RoleEntity =
        RoleEntity.find { RoleTable.name eq type.name }.firstOrNull() ?: RoleEntity.create(type.name, type.displayName)

    private fun grant(type: MemberType, vararg permissions: Permission) = permissions.forEach { permission ->
        val role = role(type)
        val entity = PermissionEntity.find { PermissionTable.name eq permission.name }.firstOrNull()
            ?: PermissionEntity.create(permission.name, permission.displayName)
        RolePermissionEntity
            .find { (RolePermissionTable.roleId eq role.id) and (RolePermissionTable.permissionId eq entity.id) }
            .firstOrNull() ?: RolePermissionEntity.create(role, entity)
    }

    companion object {

        const val PASSWORD = "InitialPass123!"
        const val CHANGED_PASSWORD = "ChangedPass123!"
        const val TEMPORARY_PASSWORD = "TemporaryPass123!"
        const val WRONG_PASSWORD = "WrongPass123!"
        const val PHONE_NUMBER = "01098765432"
        const val MEMBER_NAME = "테스트직원"
    }
}

/** 테스트가 만든 회원과 지금 비밀번호 */
data class SavedMember(
    val id: UUID,
    val loginId: String,
    val email: String,
    val password: String,
)

/** 로그인한 회원과 요청에 붙일 헤더 */
data class LoggedIn(
    val member: SavedMember,
    val headers: Map<String, String>,
)

/** 감사 로그 한 줄 */
data class AuditRow(
    val actorId: String?,
    val actorType: AuditActorType,
    val action: String,
    val targetId: String?,
    val result: AuditResult,
    val detail: String,
)
