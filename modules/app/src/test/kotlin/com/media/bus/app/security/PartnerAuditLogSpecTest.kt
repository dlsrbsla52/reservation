package com.media.bus.app.security

import com.media.bus.app.support.AuditRow
import com.media.bus.app.support.PartnerApiFixture
import com.media.bus.app.support.PartnerApiFixture.Companion.CHANGED_PASSWORD
import com.media.bus.app.support.PartnerApiFixture.Companion.PASSWORD
import com.media.bus.app.support.PartnerApiFixture.Companion.PHONE_NUMBER
import com.media.bus.app.support.PartnerApiFixture.Companion.TEMPORARY_PASSWORD
import com.media.bus.app.support.PartnerApiFixture.Companion.WRONG_PASSWORD
import com.media.bus.app.support.PartnerApiTestConfig
import com.media.bus.app.web.BusAppContextTest
import com.media.bus.contract.entity.member.MemberType
import com.media.bus.contract.security.LoginSite
import com.media.bus.iam.audit.entity.AuditLogTable
import com.media.bus.iam.audit.entity.enumerated.AuditActorType
import com.media.bus.iam.audit.entity.enumerated.AuditResult
import org.assertj.core.api.Assertions.assertThat
import org.jetbrains.exposed.v1.core.eq
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.context.annotation.Import
import java.util.*

/** 파트너가 한 일과 관리자가 파트너 계정에 한 일이 감사 로그에 남고 개인정보는 남지 않는지 실제 DB로 확인한다 */
@BusAppContextTest
@Import(PartnerApiTestConfig::class)
@DisplayName("파트너 감사 로그")
class PartnerAuditLogSpecTest {

    @Autowired
    private lateinit var api: PartnerApiFixture

    @BeforeEach
    fun setUp() = api.prepareTables()

    @Test
    fun `파트너의 로그인과 로그아웃과 비밀번호 변경은 PARTNER로 남는다`() {
        val partner = api.createPartner()
        api.assertSuccess(api.send("POST", "/auth/admin/logout", api.logInAsAdminSite(partner)))
        api.assertSuccess(api.changePassword(api.logInAsAdminSite(partner), partner.password, CHANGED_PASSWORD))

        val rows = rowsBy(partner.id)

        assertThat(rows.map { it.action }).containsExactly("LOGIN", "LOGOUT", "LOGIN", "PASSWORD_CHANGE")
        assertThat(rows).allMatch { it.actorType == AuditActorType.PARTNER && it.result == AuditResult.SUCCESS }
    }

    @Test
    fun `파트너가 비밀번호를 바꾸지 못한 시도도 PARTNER로 남는다`() {
        val partner = api.createPartner()
        val session = api.logInAsAdminSite(partner)

        api.assertRejected(api.changePassword(session, WRONG_PASSWORD, CHANGED_PASSWORD), 401, "A0015")
        api.assertRejected(api.changePassword(session, partner.password, partner.password), 400, "A0016")

        val failures = rowsBy(partner.id).filter { it.action == "PASSWORD_CHANGE" }
        assertThat(failures.map { it.actorType to it.result }).hasSize(2).containsOnly(AuditActorType.PARTNER to AuditResult.FAILURE)
    }

    @ParameterizedTest
    @CsvSource("ADMIN_USER, ADMIN, ADMIN", "ADMIN_MASTER, ADMIN, ADMIN", "ADMIN_DEVELOPER, ADMIN, ADMIN", "MEMBER, USER, MEMBER")
    fun `관리자의 비밀번호 변경은 ADMIN으로, 일반 회원은 MEMBER로 남는다`(
        type: MemberType,
        site: LoginSite,
        actorType: AuditActorType,
    ) {
        val member = api.loggedIn(api.saveMember(type), type, site)

        api.assertSuccess(api.changePassword(member.headers, PASSWORD, CHANGED_PASSWORD))

        val row = rowsBy(member.member.id).single()
        assertThat(row.action to row.actorType).isEqualTo("PASSWORD_CHANGE" to actorType)
    }

    @Test
    fun `계정 만들기와 재발급과 정지와 해제와 로그아웃은 한 관리자와 대상 계정을 남긴다`() {
        val admin = api.admin()
        val agencyId = api.saveAgency()
        val partner = api.createPartner(agencyId, admin)
        val account = "${api.accountsPath(agencyId)}/${partner.id}"

        api.assertSuccess(api.send("POST", "$account/temporary-password", admin.headers, """{"password":"$TEMPORARY_PASSWORD"}"""))
        api.assertSuccess(api.send("PUT", "$account/suspend", admin.headers, """{"reason":"테스트 정지"}"""))
        api.assertSuccess(api.send("PUT", "$account/unsuspend", admin.headers, """{"reason":"테스트 해제"}"""))
        api.assertSuccess(api.send("POST", "$account/logout", admin.headers))

        val rows = rowsBy(admin.member.id)
        assertThat(rows.map { it.action }).containsExactly(
            "PARTNER_ACCOUNT_CREATE",
            "PARTNER_PASSWORD_REISSUE",
            "MEMBER_SUSPEND",
            "MEMBER_UNSUSPEND",
            "MEMBER_FORCE_LOGOUT",
        )
        assertThat(rows).allMatch {
            it.targetId == partner.id.toString() && it.actorType == AuditActorType.ADMIN && it.result == AuditResult.SUCCESS
        }
        assertThat(rows.joinToString { it.detail })
            .doesNotContainIgnoringCase(
                PASSWORD,
                TEMPORARY_PASSWORD,
                partner.email,
                PHONE_NUMBER,
                "\"password\"",
                "\"email\"",
                "\"phoneNumber\"",
            )
    }

    @Test
    fun `계정 목록 조회는 MEMBER_SEARCH로 건수만 남긴다`() {
        val admin = api.admin()
        val agencyId = api.saveAgency()
        val accounts = List(2) { api.createPartner(agencyId) }

        api.assertSuccess(api.send("GET", api.accountsPath(agencyId), admin.headers))

        val row = rowsBy(admin.member.id).single()
        assertThat(row.action to row.actorType).isEqualTo("MEMBER_SEARCH" to AuditActorType.ADMIN)
        assertThat(row.targetId).isNull()
        assertThat(api.json(row.detail).path("count").asInt()).isEqualTo(2)
        assertThat(row.detail).doesNotContain(PHONE_NUMBER, "테스트직원")
        assertThat(row.detail).doesNotContain(accounts.flatMap { listOf(it.loginId, it.email, it.id.toString()) })
    }

    private fun rowsBy(actorId: UUID): List<AuditRow> = api.auditRows { AuditLogTable.actorId eq actorId.toString() }
}
