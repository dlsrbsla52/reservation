package com.media.bus.app.security

import com.media.bus.app.support.LoggedIn
import com.media.bus.app.support.PartnerApiFixture
import com.media.bus.app.support.PartnerApiFixture.Companion.TEMPORARY_PASSWORD
import com.media.bus.app.support.PartnerApiTestConfig
import com.media.bus.app.support.SavedMember
import com.media.bus.app.web.BusAppContextTest
import com.media.bus.contract.entity.member.MemberType
import com.media.bus.contract.entity.member.Permission
import com.media.bus.contract.security.LoginSite
import com.media.bus.iam.audit.AuditAction
import com.media.bus.iam.audit.entity.AuditLogTable
import com.media.bus.iam.audit.entity.enumerated.AuditResult
import com.media.bus.iam.auth.entity.*
import com.media.bus.iam.member.entity.MemberEntity
import com.media.bus.iam.member.entity.enumerated.MemberStatus
import com.media.bus.iam.partner.entity.SalesAgencyMemberTable
import org.assertj.core.api.Assertions.assertThat
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.EnumSource
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.context.annotation.Import
import java.net.http.HttpResponse
import java.util.*

/** 활성이 아닌 관리자의 남은 세션으로 파트너 계정, 강제 로그아웃, 역할 권한을 다룰 수 없는지 실제 요청과 DB로 확인한다 */
@BusAppContextTest
@Import(PartnerApiTestConfig::class, FailingSessionStoreConfig::class)
@DisplayName("파트너 계정·강제 로그아웃·역할 권한을 요청한 관리자의 상태")
class RemainingRequesterStatusSpecTest {

    @Autowired
    private lateinit var api: PartnerApiFixture

    @Autowired
    private lateinit var sessionStore: FailingSessionRepository

    @BeforeEach
    fun setUp() = api.prepareTables()

    @Nested
    @DisplayName("활성이 아닌 요청자")
    inner class InactiveRequester {

        @ParameterizedTest
        @EnumSource(MemberStatus::class, names = ["ACTIVE"], mode = EnumSource.Mode.EXCLUDE)
        fun `파트너 계정을 만들면 A0069이고 회원도 회사 연결도 생기지 않는다`(status: MemberStatus) {
            val requester = masterWithLeftoverSession(status)
            val agencyId = api.saveAgency()
            val loginId = api.newLoginId()

            assertRequesterRejected(createAccount(agencyId, loginId, requester))

            assertThat(api.existsLoginId(loginId)).isFalse()
            assertThat(linkedMemberIdsOf(agencyId)).isEmpty()
        }

        @ParameterizedTest
        @EnumSource(MemberStatus::class, names = ["ACTIVE"], mode = EnumSource.Mode.EXCLUDE)
        fun `파트너의 임시 비밀번호를 발급하면 A0069이고 비밀번호와 세션이 그대로다`(status: MemberStatus) {
            val requester = masterWithLeftoverSession(status)
            val agencyId = api.saveAgency()
            val partner = api.readyPartner(agencyId)
            val before = passwordStateOf(partner.member)

            assertRequesterRejected(reissue(agencyId, partner.member.id, requester))

            assertThat(passwordStateOf(partner.member)).isEqualTo(before)
            api.assertLoggedIn(partner.headers)
        }

        @ParameterizedTest
        @EnumSource(MemberStatus::class, names = ["ACTIVE"], mode = EnumSource.Mode.EXCLUDE)
        fun `회원을 강제 로그아웃하면 A0069이고 대상의 세션이 살아 있다`(status: MemberStatus) {
            val requester = masterWithLeftoverSession(status)
            val target = memberSession()

            assertRequesterRejected(logoutMember(target.member.id, requester))

            api.assertLoggedIn(target.headers)
        }

        @ParameterizedTest
        @EnumSource(MemberStatus::class, names = ["ACTIVE"], mode = EnumSource.Mode.EXCLUDE)
        fun `파트너를 로그아웃하면 A0069이고 대상의 세션이 살아 있다`(status: MemberStatus) {
            val requester = masterWithLeftoverSession(status)
            val agencyId = api.saveAgency()
            val partner = api.readyPartner(agencyId)

            assertRequesterRejected(logoutPartner(agencyId, partner.member.id, requester))

            api.assertLoggedIn(partner.headers)
        }

        @ParameterizedTest
        @EnumSource(MemberStatus::class, names = ["ACTIVE"], mode = EnumSource.Mode.EXCLUDE)
        fun `역할에 권한을 할당하면 A0069이고 권한 목록이 그대로다`(status: MemberStatus) {
            val requester = masterWithLeftoverSession(status)
            val roleId = saveRole(Permission.READ)

            assertRequesterRejected(assign(roleId, Permission.WRITE, requester))

            assertThat(permissionsOf(roleId)).containsExactly(Permission.READ.name)
        }

        @ParameterizedTest
        @EnumSource(MemberStatus::class, names = ["ACTIVE"], mode = EnumSource.Mode.EXCLUDE)
        fun `역할에서 권한을 해제하면 A0069이고 권한 목록이 그대로다`(status: MemberStatus) {
            val requester = masterWithLeftoverSession(status)
            val roleId = saveRole(Permission.READ, Permission.WRITE)

            assertRequesterRejected(revoke(roleId, Permission.WRITE, requester))

            assertThat(permissionsOf(roleId)).containsExactlyInAnyOrder(Permission.READ.name, Permission.WRITE.name)
        }

        @ParameterizedTest
        @EnumSource(MemberStatus::class, names = ["ACTIVE"], mode = EnumSource.Mode.EXCLUDE)
        fun `거절된 여섯 요청은 성공 감사 로그를 남기지 않는다`(status: MemberStatus) {
            val requester = masterWithLeftoverSession(status)

            sendAll(requester).forEach(::assertRequesterRejected)

            assertThat(successActionsBy(requester)).isEmpty()
        }

        /** 정지는 세션 지우기만 실패하게 만든 실제 요청으로, 나머지 상태는 DB에서 바꿔 요청자의 세션을 남긴다 */
        private fun masterWithLeftoverSession(status: MemberStatus): LoggedIn {
            val master = api.admin()

            if (status == MemberStatus.SUSPENDED) {
                val suspender = api.admin()
                val path = "/admin/members/${master.member.id}/suspend"
                api.assertSuccess(
                    sessionStore.whileFailing(SessionStorePart.DELETE) {
                        api.send("PUT", path, suspender.headers, """{"reason":"점검"}""")
                    },
                )
            } else {
                api.inTransaction { MemberEntity[master.member.id].status = status }
            }

            assertThat(api.statusOf(master.member.id)).isEqualTo(status)
            api.assertLoggedIn(master.headers)

            return master
        }

        private fun assertRequesterRejected(response: HttpResponse<String>) = api.assertRejected(response, 403, "A0069")
    }

    @Nested
    @DisplayName("활성 최고 관리자")
    inner class ActiveRequester {

        @Test
        fun `파트너 계정을 만들면 회원이 생기고 회사에 연결된다`() {
            val agencyId = api.saveAgency()
            val loginId = api.newLoginId()

            val response = createAccount(agencyId, loginId, api.admin())

            api.assertSuccess(response)
            assertThat(api.existsLoginId(loginId)).isTrue()
            assertThat(linkedMemberIdsOf(agencyId)).containsExactly(UUID.fromString(api.data(response).path("memberId").asString()))
        }

        @Test
        fun `파트너의 임시 비밀번호를 발급하면 비밀번호가 바뀌고 세션이 끝난다`() {
            val agencyId = api.saveAgency()
            val partner = api.readyPartner(agencyId)
            val before = passwordStateOf(partner.member)

            api.assertSuccess(reissue(agencyId, partner.member.id, api.admin()))

            val after = passwordStateOf(partner.member)
            assertThat(after.hash).isNotEqualTo(before.hash)
            assertThat(after.revision).isNotEqualTo(before.revision)
            assertThat(after.changeRequired).isTrue()
            api.assertLoggedOut(partner.headers)
            api.assertSuccess(api.requestLogIn(partner.member.loginId, TEMPORARY_PASSWORD))
        }

        @Test
        fun `회원을 강제 로그아웃하면 세션이 끝난다`() {
            val target = memberSession()
            api.assertLoggedIn(target.headers)

            api.assertSuccess(logoutMember(target.member.id, api.admin()))

            api.assertLoggedOut(target.headers)
        }

        @Test
        fun `파트너를 로그아웃하면 세션이 끝난다`() {
            val agencyId = api.saveAgency()
            val partner = api.readyPartner(agencyId)
            api.assertLoggedIn(partner.headers)

            api.assertSuccess(logoutPartner(agencyId, partner.member.id, api.admin()))

            api.assertLoggedOut(partner.headers)
        }

        @Test
        fun `역할에 권한을 할당하면 생기고 해제하면 없어진다`() {
            val requester = api.admin()
            val roleId = saveRole(Permission.READ)

            api.assertSuccess(assign(roleId, Permission.WRITE, requester))
            assertThat(permissionsOf(roleId)).containsExactlyInAnyOrder(Permission.READ.name, Permission.WRITE.name)

            api.assertSuccess(revoke(roleId, Permission.WRITE, requester))
            assertThat(permissionsOf(roleId)).containsExactly(Permission.READ.name)
        }

        @Test
        fun `성공한 여섯 요청은 성공 감사 로그를 한 줄씩 남긴다`() {
            val requester = api.admin()

            sendAll(requester).forEach(api::assertSuccess)

            assertThat(successActionsBy(requester)).containsExactlyInAnyOrder(
                AuditAction.PARTNER_ACCOUNT_CREATE,
                AuditAction.PARTNER_PASSWORD_REISSUE,
                AuditAction.MEMBER_FORCE_LOGOUT,
                AuditAction.MEMBER_FORCE_LOGOUT,
                AuditAction.ROLE_PERMISSION_ASSIGN,
                AuditAction.ROLE_PERMISSION_REVOKE,
            )
        }
    }

    @Nested
    @DisplayName("로그아웃할 수 없는 대상")
    inner class UnknownTarget {

        @Test
        fun `없는 회원의 강제 로그아웃은 404 A0010이다`() {
            api.assertRejected(logoutMember(UUID.randomUUID(), api.admin()), 404, "A0010")
        }

        @Test
        fun `그 회사 계정이 아닌 회원의 파트너 로그아웃은 404 A0051이고 세션이 살아 있다`() {
            val requester = api.admin()
            val agencyId = api.saveAgency()
            val others = listOf(api.readyPartner(), memberSession())

            others.forEach {
                api.assertRejected(logoutPartner(agencyId, it.member.id, requester), 404, "A0051")
                api.assertLoggedIn(it.headers)
            }
            api.assertRejected(logoutPartner(agencyId, UUID.randomUUID(), requester), 404, "A0051")
        }
    }

    /** 대상을 새로 준비해 여섯 요청을 한 번씩 보낸다 */
    private fun sendAll(requester: LoggedIn): List<HttpResponse<String>> {
        val agencyId = api.saveAgency()
        val partner = api.createPartner(agencyId)

        return listOf(
            createAccount(agencyId, api.newLoginId(), requester),
            reissue(agencyId, partner.id, requester),
            logoutMember(memberSession().member.id, requester),
            logoutPartner(agencyId, partner.id, requester),
            assign(saveRole(), Permission.READ, requester),
            revoke(saveRole(Permission.READ), Permission.READ, requester),
        )
    }

    private fun createAccount(
        agencyId: UUID,
        loginId: String,
        requester: LoggedIn,
    ): HttpResponse<String> = api.send("POST", api.accountsPath(agencyId), requester.headers, api.accountBody(loginId))

    private fun reissue(
        agencyId: UUID,
        memberId: UUID,
        requester: LoggedIn,
    ): HttpResponse<String> = api.send(
        "POST",
        "${api.accountsPath(agencyId)}/$memberId/temporary-password",
        requester.headers,
        """{"password":"$TEMPORARY_PASSWORD"}""",
    )

    private fun logoutMember(memberId: UUID, requester: LoggedIn): HttpResponse<String> =
        api.send("POST", "/admin/members/$memberId/logout", requester.headers)

    private fun logoutPartner(
        agencyId: UUID,
        memberId: UUID,
        requester: LoggedIn,
    ): HttpResponse<String> = api.send("POST", "${api.accountsPath(agencyId)}/$memberId/logout", requester.headers)

    private fun assign(
        roleId: UUID,
        permission: Permission,
        requester: LoggedIn,
    ): HttpResponse<String> =
        api.send("POST", "$ROLES_PATH/$roleId/permissions", requester.headers, """{"permissionName":"${permission.name}"}""")

    private fun revoke(
        roleId: UUID,
        permission: Permission,
        requester: LoggedIn,
    ): HttpResponse<String> = api.send("DELETE", "$ROLES_PATH/$roleId/permissions/${permission.name}", requester.headers)

    private fun memberSession(): LoggedIn = api.loggedIn(api.saveMember(MemberType.MEMBER), MemberType.MEMBER, LoginSite.USER)

    /** 다른 테스트가 쓰는 역할을 건드리지 않도록 이 테스트만 쓰는 역할을 만든다 */
    private fun saveRole(vararg permissions: Permission): UUID = api.inTransaction {
        val role = RoleEntity.create("T_${UUID.randomUUID().toString().take(8)}", "테스트 역할")
        permissions.forEach { permission ->
            RolePermissionEntity.create(role, PermissionEntity.find { PermissionTable.name eq permission.name }.single())
        }
        role.id.value
    }

    private fun permissionsOf(roleId: UUID): List<String> = api.inTransaction {
        RolePermissionEntity.find { RolePermissionTable.roleId eq roleId }.map { it.permission.name }
    }

    private fun linkedMemberIdsOf(agencyId: UUID): List<UUID> = api.inTransaction {
        SalesAgencyMemberTable.selectAll().where { SalesAgencyMemberTable.agencyId eq agencyId }.map { it[SalesAgencyMemberTable.memberId] }
    }

    private fun passwordStateOf(member: SavedMember): PasswordState = api.inTransaction {
        val entity = MemberEntity[member.id]
        PasswordState(entity.password, entity.passwordRevision, entity.passwordChangeRequired)
    }

    private fun successActionsBy(requester: LoggedIn): List<String> =
        api.auditRows { AuditLogTable.actorId eq requester.member.id.toString() }
            .filter { it.result == AuditResult.SUCCESS && it.action in AUDITED_ACTIONS }
            .map { it.action }

    /** 거절된 재발급이 바꾸면 안 되는 비밀번호 상태 */
    private data class PasswordState(
        val hash: String,
        val revision: UUID?,
        val changeRequired: Boolean,
    )

    private companion object {

        const val ROLES_PATH = "/admin/authorization/roles"
        val AUDITED_ACTIONS = setOf(
            AuditAction.PARTNER_ACCOUNT_CREATE,
            AuditAction.PARTNER_PASSWORD_REISSUE,
            AuditAction.MEMBER_FORCE_LOGOUT,
            AuditAction.ROLE_PERMISSION_ASSIGN,
            AuditAction.ROLE_PERMISSION_REVOKE,
        )
    }
}
