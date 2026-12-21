package com.media.bus.app.security

import com.media.bus.app.support.PartnerApiFixture
import com.media.bus.app.support.PartnerApiFixture.Companion.PASSWORD
import com.media.bus.app.support.PartnerApiFixture.Companion.WRONG_PASSWORD
import com.media.bus.app.support.PartnerApiTestConfig
import com.media.bus.app.web.BusAppContextTest
import com.media.bus.contract.entity.member.MemberType
import com.media.bus.contract.security.LoginSite
import com.media.bus.iam.sales.entity.SalesAgencyEntity
import com.media.bus.iam.sales.entity.enums.SalesAgencyStatus
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.context.annotation.Import
import java.time.Instant

/** 파트너가 어느 사이트에, 어떤 회사에 속해 있을 때 로그인할 수 있는지 실제 요청으로 확인한다 */
@BusAppContextTest
@Import(PartnerApiTestConfig::class)
@DisplayName("파트너 로그인")
class PartnerLoginSpecTest {

    @Autowired
    private lateinit var api: PartnerApiFixture

    @BeforeEach
    fun setUp() = api.prepareTables()

    @Test
    fun `파트너는 관리자 사이트에 로그인하고 일반 사이트 로그인은 A0019로 거절된다`() {
        val partner = api.createPartner()

        api.assertLoggedIn(api.logInAsAdminSite(partner))
        api.assertRejected(api.requestLogIn(partner.loginId, partner.password, LoginSite.USER), 403, "A0019")
    }

    @Test
    fun `회사에 연결되지 않은 파트너는 비밀번호가 맞아도 A0049로 거절된다`() {
        val unlinked = api.saveMember(MemberType.PARTNER)

        api.assertRejected(api.requestLogIn(unlinked.loginId, unlinked.password), 403, "A0049")
    }

    @Test
    fun `거래가 중지된 회사의 파트너는 비밀번호가 맞아도 A0049로 거절된다`() {
        val agencyId = api.saveAgency()
        val partner = api.createPartner(agencyId)

        api.changeAgency(agencyId, SalesAgencyStatus.INACTIVE)

        api.assertRejected(api.requestLogIn(partner.loginId, partner.password), 403, "A0049")
    }

    @Test
    fun `비밀번호가 틀리면 회사 상태와 상관없이 같은 로그인 실패로 응답한다`() {
        val active = api.createPartner()
        val stoppedAgencyId = api.saveAgency()
        val stopped = api.createPartner(stoppedAgencyId)
        api.changeAgency(stoppedAgencyId, SalesAgencyStatus.INACTIVE)
        val unlinked = api.saveMember(MemberType.PARTNER)

        val failures = listOf(active.loginId, stopped.loginId, unlinked.loginId, api.newLoginId()).map { api.requestLogIn(it, WRONG_PASSWORD) }

        failures.forEach { api.assertRejected(it, 401, "00221") }
        assertThat(failures.map(api::message).distinct()).describedAs("거래 중·중지·연결 없음·없는 아이디의 문구").hasSize(1)
    }

    @Test
    fun `로그인한 뒤 거래가 중지되면 그 회사 계정의 세션이 모두 끝난다`() {
        val agencyId = api.saveAgency()
        val first = api.createPartner(agencyId)
        val second = api.createPartner(agencyId)
        val sessions = listOf(first, first, second).map(api::logInAsAdminSite)
        sessions.forEach(api::assertLoggedIn)

        api.changeAgency(agencyId, SalesAgencyStatus.INACTIVE)

        sessions.forEach(api::assertLoggedOut)
    }

    @Test
    fun `다른 회사가 중지되거나 우리 회사 이름만 바뀌면 로그인이 유지된다`() {
        val agencyId = api.saveAgency()
        val session = api.logInAsAdminSite(api.createPartner(agencyId))
        api.assertLoggedIn(session)

        api.changeAgency(api.saveAgency(), SalesAgencyStatus.INACTIVE)
        api.changeAgency(agencyId, SalesAgencyStatus.ACTIVE)

        api.assertLoggedIn(session)
    }

    @Test
    fun `로그인을 다시 확인할 때 거래 중인 회사에 속하지 않으면 로그인하지 않은 것으로 본다`() {
        val stoppedAgencyId = api.saveAgency()
        val stopped = api.createPartner(stoppedAgencyId)
        val active = api.createPartner()
        val unlinked = api.saveMember(MemberType.PARTNER)
        api.inTransaction { SalesAgencyEntity[stoppedAgencyId].status = SalesAgencyStatus.INACTIVE }

        val sessions = listOf(stopped, unlinked, active).map {
            api.loggedIn(it, MemberType.PARTNER, LoginSite.ADMIN, checkedAt = Instant.EPOCH).headers
        }

        api.assertLoggedOut(sessions[0])
        api.assertLoggedOut(sessions[1])
        api.assertLoggedIn(sessions[2])
    }

    @Test
    fun `거래 중지된 회사에도 계정을 만들 수 있고 거래를 다시 시작하면 그 계정이 로그인된다`() {
        val agencyId = api.saveAgency()
        api.changeAgency(agencyId, SalesAgencyStatus.INACTIVE)

        val partner = api.createPartner(agencyId)
        api.assertRejected(api.requestLogIn(partner.loginId, partner.password), 403, "A0049")
        api.changeAgency(agencyId, SalesAgencyStatus.ACTIVE)

        api.assertLoggedIn(api.logInAsAdminSite(partner))
    }

    @Test
    fun `거래를 다시 시작해도 따로 정지한 계정은 정지된 채로 남는다`() {
        val agencyId = api.saveAgency()
        val suspended = api.createPartner(agencyId)
        val suspend = "${api.accountsPath(agencyId)}/${suspended.id}/suspend"
        api.assertSuccess(api.send("PUT", suspend, api.admin().headers, """{"reason":"테스트 정지"}"""))

        api.changeAgency(agencyId, SalesAgencyStatus.INACTIVE)
        api.changeAgency(agencyId, SalesAgencyStatus.ACTIVE)

        api.assertRejected(api.requestLogIn(suspended.loginId, suspended.password), 401, "00253")
    }

    @Test
    fun `공개 회원가입에 PARTNER를 넣으면 관리자 유형처럼 거절되고 회원이 생기지 않는다`() {
        val loginId = api.newLoginId()
        val body = """{"memberName":"테스트직원","loginId":"$loginId","password":"$PASSWORD","email":"${api.emailOf(loginId)}",
            "phoneNumber":"01098765432","memberType":"PARTNER"}"""

        api.assertRejected(api.send("POST", "/auth/register", emptyMap(), body), 403, "00257")

        assertThat(api.existsLoginId(loginId)).isFalse()
    }
}
