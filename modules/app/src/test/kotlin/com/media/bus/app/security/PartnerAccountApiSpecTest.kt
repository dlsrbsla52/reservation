package com.media.bus.app.security

import com.media.bus.app.support.LoggedIn
import com.media.bus.app.support.PartnerApiFixture
import com.media.bus.app.support.PartnerApiFixture.Companion.CHANGED_PASSWORD
import com.media.bus.app.support.PartnerApiFixture.Companion.MEMBER_NAME
import com.media.bus.app.support.PartnerApiFixture.Companion.PASSWORD
import com.media.bus.app.support.PartnerApiFixture.Companion.PHONE_NUMBER
import com.media.bus.app.support.PartnerApiFixture.Companion.TEMPORARY_PASSWORD
import com.media.bus.app.support.PartnerApiTestConfig
import com.media.bus.app.support.SavedMember
import com.media.bus.app.web.BusAppContextTest
import com.media.bus.contract.entity.member.MemberType
import com.media.bus.contract.entity.member.Permission
import com.media.bus.contract.security.LoginSite
import com.media.bus.iam.admin.entity.CommissionRateHistoryTable
import com.media.bus.iam.admin.entity.ManagerCommissionTable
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
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.EnumSource
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.context.annotation.Import
import tools.jackson.databind.JsonNode
import java.net.http.HttpResponse
import java.time.OffsetDateTime
import java.util.*

/** 관리자가 파트너 계정을 만들고 다루는 API를 실제 요청과 DB로 확인한다 */
@BusAppContextTest
@Import(PartnerApiTestConfig::class)
@DisplayName("파트너 계정 관리 API")
class PartnerAccountApiSpecTest {

    @Autowired
    private lateinit var api: PartnerApiFixture

    @BeforeEach
    fun setUp() = api.prepareTables()

    @Nested
    @DisplayName("계정 만들기와 목록")
    inner class Create {

        @ParameterizedTest
        @EnumSource(MemberType::class, names = ["ADMIN_MASTER", "ADMIN_DEVELOPER"])
        fun `만든 계정은 API 계약의 칸만 돌려주고 회사에 연결된다`(type: MemberType) {
            val admin = api.admin(type)
            val agencyId = api.saveAgency()
            val loginId = api.newLoginId()

            val response = api.send("POST", api.accountsPath(agencyId), admin.headers, api.accountBody(loginId))

            api.assertSuccess(response)
            val account = api.data(response)
            assertAccount(account, loginId)
            assertThat(response.body()).doesNotContain(PASSWORD, "\"password\"", "$2")
            val memberId = UUID.fromString(account.path("memberId").asString())
            assertThat(api.roleOf(memberId)).isEqualTo("PARTNER")
            assertThat(linksOf(memberId)).containsExactly(agencyId to admin.member.id)
        }

        @Test
        fun `목록은 그 회사의 계정만 만들 때와 같은 칸으로 돌려준다`() {
            val agencyId = api.saveAgency()
            val accounts = List(2) { api.createPartner(agencyId) }
            api.createPartner()

            val response = accountsOf(agencyId)

            assertThat(response.map { it.path("memberId").asString() })
                .containsExactlyInAnyOrderElementsOf(accounts.map { it.id.toString() })
            accounts.forEach { account -> assertAccount(response.single { it.path("loginId").asString() == account.loginId }, account.loginId) }
        }

        @Test
        fun `계정이 없는 회사의 목록은 비어 있다`() {
            assertThat(accountsOf(api.saveAgency())).isEmpty()
        }

        @Test
        fun `만든 계정은 비밀번호를 바꾸기 전까지 A0034이고 바꾸고 다시 로그인하면 쓸 수 있다`() {
            val agencyId = api.saveAgency()
            val partner = api.createPartner(agencyId)
            val first = api.logInAsAdminSite(partner)

            api.assertRejected(api.send("GET", "/partner/me", first), 403, "A0034")
            api.assertRejected(api.send("GET", "/auth/sessions", first), 403, "A0034")
            api.assertSuccess(api.changePassword(first, partner.password, CHANGED_PASSWORD))

            api.assertLoggedOut(first)
            val second = api.logInAsAdminSite(partner.copy(password = CHANGED_PASSWORD))
            api.assertSuccess(api.send("GET", "/auth/sessions", second))
            assertThat(accountsOf(agencyId).single().path("passwordChangeRequired").asBoolean()).isFalse()
        }

        @ParameterizedTest
        @EnumSource(MemberType::class, names = ["MEMBER", "ADMIN_USER"])
        fun `이미 있는 회원의 아이디나 이메일이면 관리자 계정 만들기와 같은 코드로 거절된다`(type: MemberType) {
            val admin = api.admin()
            val agencyId = api.saveAgency()
            val existing = api.saveMember(type)
            val loginId = api.newLoginId()

            val sameLoginId = api.accountBody(existing.loginId, email = api.emailOf(loginId))
            val sameEmail = api.accountBody(loginId, email = existing.email)

            assertDuplicated(admin, agencyId, sameLoginId, sameEmail)
            assertThat(accountsOf(agencyId)).isEmpty()
            assertThat(api.existsLoginId(loginId)).isFalse()
        }

        @Test
        fun `다른 회사 파트너의 아이디나 이메일로도 만들 수 없다`() {
            val admin = api.admin()
            val agencyId = api.saveAgency()
            val existing = api.createPartner()
            val loginId = api.newLoginId()

            val sameLoginId = api.accountBody(existing.loginId, email = api.emailOf(loginId))
            val sameEmail = api.accountBody(loginId, email = existing.email)

            assertDuplicated(admin, agencyId, sameLoginId, sameEmail)
            assertThat(accountsOf(agencyId)).isEmpty()
        }

        @Test
        fun `기본 수수료 행을 만들지 않는다`() {
            val partner = api.createPartner()

            val commissions = api.inTransaction {
                ManagerCommissionTable.selectAll().where { ManagerCommissionTable.memberId eq partner.id }.count() +
                    CommissionRateHistoryTable.selectAll().where { CommissionRateHistoryTable.memberId eq partner.id }.count()
            }

            assertThat(commissions).isZero()
        }

        @Test
        fun `없는 회사에 만들면 A0035이고 회원이 남지 않는다`() {
            val loginId = api.newLoginId()

            val response = api.send("POST", api.accountsPath(UUID.randomUUID()), api.admin().headers, api.accountBody(loginId))

            api.assertRejected(response, 404, "A0035")
            assertThat(api.existsLoginId(loginId)).isFalse()
        }

        @Test
        fun `입력 형식이 관리자 계정 만들기와 다르면 400이고 계정이 생기지 않는다`() {
            val admin = api.admin()
            val agencyId = api.saveAgency()
            val loginId = api.newLoginId()

            val invalid = listOf(
                api.accountBody("한글아이디", email = api.emailOf(loginId)),
                api.accountBody("abc", email = api.emailOf(loginId)),
                api.accountBody(loginId, password = "Short1!"),
                api.accountBody(loginId, password = "OnlyLetters!"),
                api.accountBody(loginId, email = "not-an-email"),
                api.accountBody(loginId, phoneNumber = "010-9876-5432"),
                api.accountBody(loginId, memberName = "열한글자가넘는이름이다"),
            ).map { api.send("POST", api.accountsPath(agencyId), admin.headers, it) }

            invalid.forEach { api.assertRejected(it, 400, "00260") }
            assertThat(accountsOf(agencyId)).isEmpty()
        }

        private fun assertDuplicated(
            admin: LoggedIn,
            agencyId: UUID,
            sameLoginId: String,
            sameEmail: String,
        ) {
            api.assertRejected(api.send("POST", api.accountsPath(agencyId), admin.headers, sameLoginId), 409, "00250")
            api.assertRejected(api.send("POST", api.accountsPath(agencyId), admin.headers, sameEmail), 409, "00251")
        }
    }

    @Nested
    @DisplayName("임시 비밀번호")
    inner class TemporaryPassword {

        @Test
        fun `다시 발급하면 모든 세션이 끝나고 옛 비밀번호로는 로그인되지 않는다`() {
            val agencyId = api.saveAgency()
            val partner = api.readyPartner(agencyId)
            val sessions = listOf(partner.headers, api.logInAsAdminSite(partner.member))
            sessions.forEach(api::assertLoggedIn)

            api.assertSuccess(reissue(agencyId, partner.member.id))

            sessions.forEach(api::assertLoggedOut)
            api.assertRejected(api.requestLogIn(partner.member.loginId, partner.member.password), 401, "00221")
        }

        @Test
        fun `임시 비밀번호로 로그인하면 비밀번호를 바꿔야 쓸 수 있다`() {
            val agencyId = api.saveAgency()
            val partner = api.readyPartner(agencyId)

            api.assertSuccess(reissue(agencyId, partner.member.id))

            assertThat(accountsOf(agencyId).single().path("passwordChangeRequired").asBoolean()).isTrue()
            val temporary = api.logInAsAdminSite(partner.member.copy(password = TEMPORARY_PASSWORD))
            api.assertRejected(api.send("GET", "/auth/sessions", temporary), 403, "A0034")
            api.assertSuccess(api.changePassword(temporary, TEMPORARY_PASSWORD, CHANGED_PASSWORD))
            api.assertSuccess(api.send("GET", "/auth/sessions", api.logInAsAdminSite(partner.member)))
        }

        @Test
        fun `정지된 계정에 발급해도 정지는 풀리지 않는다`() {
            val agencyId = api.saveAgency()
            val partner = api.createPartner(agencyId)
            api.assertSuccess(suspend(agencyId, partner.id))

            api.assertSuccess(reissue(agencyId, partner.id))

            assertThat(api.statusOf(partner.id)).isEqualTo(MemberStatus.SUSPENDED)
            api.assertRejected(api.requestLogIn(partner.loginId, TEMPORARY_PASSWORD), 401, "00253")
            api.assertRejected(api.requestLogIn(partner.loginId, partner.password), 401, "00221")
        }

        @Test
        fun `형식이 틀린 임시 비밀번호는 400이고 지금 비밀번호가 그대로다`() {
            val agencyId = api.saveAgency()
            val partner = api.createPartner(agencyId)

            api.assertRejected(reissue(agencyId, partner.id, password = "short1!"), 400, "00260")

            api.assertSuccess(api.requestLogIn(partner.loginId, partner.password))
        }
    }

    @Nested
    @DisplayName("정지와 로그아웃")
    inner class SuspendAndLogout {

        @ParameterizedTest
        @EnumSource(MemberType::class, names = ["ADMIN_MASTER", "ADMIN_DEVELOPER"])
        fun `최고 관리자와 개발자 관리자가 정지하면 세션이 끝나고 해제하면 다시 로그인된다`(type: MemberType) {
            val admin = api.admin(type)
            val agencyId = api.saveAgency()
            val partner = api.createPartner(agencyId)
            val session = api.logInAsAdminSite(partner)
            api.assertLoggedIn(session)

            api.assertSuccess(suspend(agencyId, partner.id, admin))

            api.assertLoggedOut(session)
            api.assertRejected(api.requestLogIn(partner.loginId, partner.password), 401, "00253")
            assertThat(accountsOf(agencyId).single().path("status").asString()).isEqualTo("SUSPENDED")

            api.assertSuccess(unsuspend(agencyId, partner.id, admin))

            assertThat(accountsOf(agencyId).single().path("status").asString()).isEqualTo("ACTIVE")
            api.assertLoggedIn(api.logInAsAdminSite(partner))
        }

        @ParameterizedTest
        @EnumSource(MemberType::class, names = ["ADMIN_MASTER", "ADMIN_DEVELOPER"])
        fun `로그아웃시키면 모든 세션이 끝나고 계정은 그대로라 다시 로그인된다`(type: MemberType) {
            val agencyId = api.saveAgency()
            val partner = api.createPartner(agencyId)
            val sessions = List(2) { api.logInAsAdminSite(partner) }
            sessions.forEach(api::assertLoggedIn)

            api.assertSuccess(logout(agencyId, partner.id, api.admin(type)))

            sessions.forEach(api::assertLoggedOut)
            assertThat(api.statusOf(partner.id)).isEqualTo(MemberStatus.ACTIVE)
            api.assertLoggedIn(api.logInAsAdminSite(partner))
        }

        @Test
        fun `정지되지 않은 계정의 해제는 회원 정지와 같은 코드로 거절되고 이미 정지된 계정의 정지는 성공하며 정지된 채로 남는다`() {
            val agencyId = api.saveAgency()
            val partner = api.createPartner(agencyId)

            api.assertRejected(unsuspend(agencyId, partner.id), 400, "A0014")
            api.assertSuccess(suspend(agencyId, partner.id))
            api.assertSuccess(suspend(agencyId, partner.id))
            assertThat(api.statusOf(partner.id)).isEqualTo(MemberStatus.SUSPENDED)
        }

        @Test
        fun `계정을 다루는 요청은 모두 데이터 없이 성공으로 응답한다`() {
            val admin = api.admin()
            val agencyId = api.saveAgency()
            val partner = api.createPartner(agencyId)

            operationsOn(agencyId, partner.id, admin).forEach {
                api.assertSuccess(it)
                assertThat(api.json(it.body()).has("data")).describedAs(it.body()).isFalse()
            }
        }

        @Test
        fun `정지와 해제는 사유가 비어 있으면 400이다`() {
            val agencyId = api.saveAgency()
            val partner = api.createPartner(agencyId)

            api.assertRejected(suspend(agencyId, partner.id, reason = " "), 400, "00260")
            api.assertRejected(unsuspend(agencyId, partner.id, reason = " "), 400, "00260")
            assertThat(api.statusOf(partner.id)).isEqualTo(MemberStatus.ACTIVE)
        }

        @Test
        fun `지금 있는 회원 정지 API는 개발자 관리자에게 여전히 403이다`() {
            val developer = api.admin(MemberType.ADMIN_DEVELOPER)
            val targets = listOf(api.createPartner(), api.saveMember(MemberType.MEMBER))

            targets.forEach {
                val response = api.send("PUT", "/admin/members/${it.id}/suspend", developer.headers, """{"reason":"테스트 정지"}""")
                api.assertRejected(response, 403, "00230")
                assertThat(api.statusOf(it.id)).isEqualTo(MemberStatus.ACTIVE)
            }
        }
    }

    @Nested
    @DisplayName("다룰 수 있는 계정과 관리자")
    inner class Boundary {

        @Test
        fun `다른 회사 계정과 회사 없는 파트너와 관리자와 일반 회원과 없는 회원은 모두 A0051이다`() {
            val admin = api.admin()
            val agencyId = api.saveAgency()
            val targets = mapOf(
                "다른 회사 파트너" to api.createPartner().id,
                "회사 없는 파트너" to api.saveMember(MemberType.PARTNER).id,
                "일반 관리자" to api.saveMember(MemberType.ADMIN_USER).id,
                "다른 최고 관리자" to api.saveMember(MemberType.ADMIN_MASTER).id,
                "요청한 관리자 자신" to admin.member.id,
                "일반 회원" to api.saveMember(MemberType.MEMBER).id,
                "없는 회원" to UUID.randomUUID(),
            )

            val results = targets.mapValues { (_, memberId) ->
                operationsOn(agencyId, memberId, admin).map { it.statusCode() to api.code(it) }.distinct()
            }

            assertThat(results).isEqualTo(targets.mapValues { listOf(404 to "A0051") })
        }

        @Test
        fun `다른 회사 경로로 다룬 계정은 비밀번호와 상태와 세션이 그대로다`() {
            val admin = api.admin()
            val agencyId = api.saveAgency()
            val ownAgencyId = api.saveAgency()
            val active = api.createPartner(ownAgencyId)
            val session = api.logInAsAdminSite(active)
            api.assertLoggedIn(session)
            val suspended = api.createPartner(ownAgencyId)
            api.assertSuccess(suspend(ownAgencyId, suspended.id))

            val responses = operationsOn(agencyId, active.id, admin) + operationsOn(agencyId, suspended.id, admin)

            responses.forEach { api.assertRejected(it, 404, "A0051") }
            api.assertLoggedIn(session)
            assertThat(api.statusOf(active.id)).isEqualTo(MemberStatus.ACTIVE)
            assertThat(api.statusOf(suspended.id)).isEqualTo(MemberStatus.SUSPENDED)
            api.assertSuccess(api.requestLogIn(active.loginId, active.password))
        }

        @Test
        fun `파트너 계정 API로 관리자를 정지하거나 로그아웃시킬 수 없다`() {
            val victim = api.admin(MemberType.ADMIN_USER)
            val agencyId = api.saveAgency()

            operationsOn(agencyId, victim.member.id, api.admin(MemberType.ADMIN_DEVELOPER))
                .forEach { api.assertRejected(it, 404, "A0051") }

            api.assertLoggedIn(victim.headers)
            assertThat(api.statusOf(victim.member.id)).isEqualTo(MemberStatus.ACTIVE)
            api.assertSuccess(api.requestLogIn(victim.member.loginId, victim.member.password))
        }

        @Test
        fun `일반 관리자는 모든 권한이 있어도 파트너 계정 API가 403이다`() {
            val agencyId = api.saveAgency()
            val partner = api.createPartner(agencyId)
            val session = api.logInAsAdminSite(partner)
            api.assertLoggedIn(session)

            assertForbidden(agencyId, partner, api.admin(MemberType.ADMIN_USER))

            api.assertLoggedIn(session)
        }

        @ParameterizedTest
        @EnumSource(MemberType::class, names = ["ADMIN_MASTER", "ADMIN_DEVELOPER"])
        fun `관리 권한이 없으면 최고 관리자와 개발자 관리자도 403이다`(type: MemberType) {
            val agencyId = api.saveAgency()
            val partner = api.createPartner(agencyId)
            val withoutManage = setOf(Permission.READ, Permission.WRITE, Permission.DELETE)

            assertForbidden(agencyId, partner, api.loggedIn(api.saveMember(type), type, LoginSite.ADMIN, withoutManage))
        }

        private fun assertForbidden(
            agencyId: UUID,
            partner: SavedMember,
            admin: LoggedIn,
        ) {
            val responses = operationsOn(agencyId, partner.id, admin) +
                api.send("GET", api.accountsPath(agencyId), admin.headers) +
                api.send("POST", api.accountsPath(agencyId), admin.headers, api.accountBody(api.newLoginId()))

            responses.forEach { api.assertRejected(it, 403, "00230") }
            assertThat(accountsOf(agencyId).map { it.path("status").asString() }).containsExactly("ACTIVE")
        }
    }

    @Nested
    @DisplayName("파트너 역할")
    inner class PartnerRole {

        @ParameterizedTest
        @EnumSource(MemberType::class, names = ["MEMBER", "BUSINESS", "ADMIN_USER", "ADMIN_DEVELOPER"])
        fun `역할 변경 API로 PARTNER를 줄 수 없다`(type: MemberType) {
            val member = api.saveMember(type)

            api.assertRejected(changeRole(member.id, "PARTNER"), 400, "A0050")

            assertThat(api.roleOf(member.id)).isEqualTo(type.name)
        }

        @ParameterizedTest
        @CsvSource("MEMBER", "BUSINESS", "ADMIN_USER", "ADMIN_MASTER", "ADMIN_DEVELOPER")
        fun `역할 변경 API로 파트너의 역할을 바꿀 수 없다`(roleName: String) {
            val partner = api.createPartner()

            api.assertRejected(changeRole(partner.id, roleName), 400, "A0050")

            assertThat(api.roleOf(partner.id)).isEqualTo("PARTNER")
        }

        @Test
        fun `관리자 계정 만들기에 PARTNER를 넣으면 A0002이고 회원이 생기지 않는다`() {
            val loginId = api.newLoginId()
            val body = """{"loginId":"$loginId","password":"$PASSWORD","email":"${api.emailOf(loginId)}",
                "phoneNumber":"$PHONE_NUMBER","memberType":"PARTNER","memberName":"$MEMBER_NAME"}"""

            api.assertRejected(api.send("POST", "/admin/members", api.admin().headers, body), 400, "A0002")

            assertThat(api.existsLoginId(loginId)).isFalse()
        }

        private fun changeRole(memberId: UUID, roleName: String): HttpResponse<String> =
            api.send("PUT", "/admin/authorization/members/$memberId/role", api.admin().headers, """{"roleName":"$roleName"}""")
    }

    private fun operationsOn(
        agencyId: UUID,
        memberId: UUID,
        admin: LoggedIn,
    ): List<HttpResponse<String>> = listOf(
        reissue(agencyId, memberId, admin),
        suspend(agencyId, memberId, admin),
        unsuspend(agencyId, memberId, admin),
        logout(agencyId, memberId, admin),
    )

    private fun reissue(
        agencyId: UUID,
        memberId: UUID,
        admin: LoggedIn = api.admin(),
        password: String = TEMPORARY_PASSWORD,
    ): HttpResponse<String> =
        api.send("POST", "${api.accountsPath(agencyId)}/$memberId/temporary-password", admin.headers, """{"password":"$password"}""")

    private fun suspend(
        agencyId: UUID,
        memberId: UUID,
        admin: LoggedIn = api.admin(),
        reason: String = "테스트 정지",
    ): HttpResponse<String> =
        api.send("PUT", "${api.accountsPath(agencyId)}/$memberId/suspend", admin.headers, """{"reason":"$reason"}""")

    private fun unsuspend(
        agencyId: UUID,
        memberId: UUID,
        admin: LoggedIn = api.admin(),
        reason: String = "테스트 해제",
    ): HttpResponse<String> =
        api.send("PUT", "${api.accountsPath(agencyId)}/$memberId/unsuspend", admin.headers, """{"reason":"$reason"}""")

    private fun logout(
        agencyId: UUID,
        memberId: UUID,
        admin: LoggedIn = api.admin(),
    ): HttpResponse<String> = api.send("POST", "${api.accountsPath(agencyId)}/$memberId/logout", admin.headers)

    private fun accountsOf(agencyId: UUID): List<JsonNode> {
        val response = api.send("GET", api.accountsPath(agencyId), api.admin().headers)
        api.assertSuccess(response)

        return api.data(response).toList()
    }

    /** 방금 만들어 아직 로그인하지 않은 계정의 칸 이름과 값이 API 계약과 같은지 확인한다 */
    private fun assertAccount(account: JsonNode, loginId: String) {
        assertThat(account.propertyNames()).containsExactlyInAnyOrder(
            "memberId",
            "loginId",
            "memberName",
            "email",
            "phoneNumber",
            "status",
            "passwordChangeRequired",
            "createdAt",
        )
        assertThat(account.path("loginId").asString()).isEqualTo(loginId)
        assertThat(account.path("memberName").asString()).isEqualTo(MEMBER_NAME)
        assertThat(account.path("email").asString()).isEqualTo(api.emailOf(loginId))
        assertThat(account.path("phoneNumber").asString()).isEqualTo(PHONE_NUMBER)
        assertThat(account.path("status").asString()).isEqualTo("ACTIVE")
        assertThat(account.path("passwordChangeRequired").asBoolean()).isTrue()
        assertThat(OffsetDateTime.parse(account.path("createdAt").asString())).isBefore(OffsetDateTime.now().plusMinutes(1))
    }

    private fun linksOf(memberId: UUID): List<Pair<UUID, UUID>> = api.inTransaction {
        SalesAgencyMemberTable.selectAll().where { SalesAgencyMemberTable.memberId eq memberId }
            .map { it[SalesAgencyMemberTable.agencyId] to it[SalesAgencyMemberTable.createdBy] }
    }
}
