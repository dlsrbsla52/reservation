package com.media.bus.app.security

import com.media.bus.app.support.PartnerApiFixture
import com.media.bus.app.support.PartnerApiFixture.Companion.CHANGED_PASSWORD
import com.media.bus.app.support.PartnerApiFixture.Companion.PASSWORD
import com.media.bus.app.support.PartnerApiTestConfig
import com.media.bus.app.web.BusAppContextTest
import com.media.bus.app.web.siteHeader
import com.media.bus.contract.entity.member.MemberType
import com.media.bus.contract.security.LoginSite
import com.media.bus.iam.member.entity.enumerated.MemberStatus
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.EnumSource
import org.junit.jupiter.params.provider.ValueSource
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.context.annotation.Import
import java.time.OffsetDateTime
import java.time.ZoneId
import java.util.*

/** 로그인한 파트너가 부를 수 있는 API와 파트너 API를 부를 수 있는 회원을 실제 요청으로 확인한다 */
@BusAppContextTest
@Import(PartnerApiTestConfig::class)
@DisplayName("파트너 접근 제한")
class PartnerAccessSpecTest {

    @Autowired
    private lateinit var api: PartnerApiFixture

    @BeforeEach
    fun setUp() = api.prepareTables()

    @Test
    fun `파트너는 관리자 API를 하나도 부를 수 없다`() {
        val agencyId = api.saveAgency()
        val partner = api.readyPartner(agencyId)
        val member = api.saveMember(MemberType.MEMBER)

        val responses = listOf(
            api.send("GET", "/admin/members", partner.headers),
            api.send("GET", "/admin/users/search", partner.headers),
            api.send("GET", "/admin/members/${member.id}", partner.headers),
            api.send("GET", "/admin/content/inquiry", partner.headers),
            api.send("GET", "/admin/regions", partner.headers),
            api.send("GET", "/admin/reservation/reservations", partner.headers),
            api.send("GET", "/admin/sales/agency", partner.headers),
            api.send("PUT", "/admin/sales/agency/$agencyId", partner.headers, """{"name":"테스트파트너","status":"ACTIVE"}"""),
            api.send("GET", api.accountsPath(agencyId), partner.headers),
            api.send("POST", api.accountsPath(agencyId), partner.headers, api.accountBody(api.newLoginId())),
            api.send("PUT", "/admin/authorization/members/${partner.member.id}/role", partner.headers, """{"roleName":"ADMIN_MASTER"}"""),
        )

        responses.forEach { api.assertRejected(it, 403, "00230") }
        assertThat(api.roleOf(partner.member.id)).isEqualTo("PARTNER")
    }

    @Test
    fun `파트너는 회원 예약과 정류장 조회와 탈퇴와 회원 정보 변경을 할 수 없고 계정은 그대로다`() {
        val partner = api.readyPartner()
        val now = OffsetDateTime.now(ZoneId.of("Asia/Seoul"))
        val reservation = """{"stopId":["${UUID.randomUUID()}"],"consultationRequestedAt":"$now",
            "desiredContractStartDate":"${now.toLocalDate().plusDays(30)}"}"""

        val responses = listOf(
            api.send("POST", "/reservation", partner.headers, reservation),
            api.send("GET", "/reservation/me", partner.headers),
            api.send("GET", "/contract/me", partner.headers),
            api.send("GET", "/stop", partner.headers),
            api.send("DELETE", "/member/withdraw", partner.headers),
            api.send("POST", "/member/deactivate", partner.headers, """{"reason":"테스트"}"""),
            api.send("POST", "/member/modify", partner.headers, """{"phoneNumber":"01099998888"}"""),
        )

        responses.forEach { api.assertRejected(it, 403, "00230") }
        assertThat(api.statusOf(partner.member.id)).isEqualTo(MemberStatus.ACTIVE)
        api.assertLoggedIn(partner.headers)
    }

    @Test
    fun `파트너는 내 정보를 보고 비밀번호를 바꾸고 로그아웃할 수 있다`() {
        val partner = api.readyPartner()

        val me = api.send("GET", "/member/me", partner.headers)
        api.assertSuccess(me)
        assertThat(api.data(me).path("memberType").asString()).isEqualTo("PARTNER")

        api.assertSuccess(api.changePassword(partner.headers, CHANGED_PASSWORD, PASSWORD))
        api.assertLoggedOut(partner.headers)

        val session = api.logInAsAdminSite(partner.member.copy(password = PASSWORD))
        api.assertSuccess(api.send("POST", "/auth/admin/logout", session))
        api.assertLoggedOut(session)
    }

    @ParameterizedTest
    @EnumSource(MemberType::class, names = ["ADMIN_USER", "ADMIN_MASTER", "ADMIN_DEVELOPER"])
    fun `관리자는 파트너 API를 부를 수 없다`(type: MemberType) {
        val admin = api.admin(type)

        assertPartnerApiForbidden(admin.headers)
    }

    @ParameterizedTest
    @EnumSource(MemberType::class, names = ["MEMBER", "BUSINESS"])
    fun `일반 회원은 파트너 API를 부를 수 없다`(type: MemberType) {
        val member = api.loggedIn(api.saveMember(type), type, LoginSite.USER)

        api.assertLoggedIn(member.headers)
        assertPartnerApiForbidden(member.headers)
    }

    @Test
    fun `파트너의 로그인 쿠키를 보내도 일반 사이트 헤더로는 파트너 API를 부를 수 없다`() {
        val partner = api.readyPartner()

        assertPartnerApiForbidden(partner.headers + siteHeader(LoginSite.USER))
        assertPartnerApiForbidden(siteHeader(LoginSite.USER))
    }

    @ParameterizedTest
    @ValueSource(strings = ["/partner/me", "/partner/bookings"])
    fun `파트너 API의 CORS는 관리자 출처만 허용한다`(path: String) {
        val fromUserSite = preflight(path, USER_ORIGIN)
        val fromAdminSite = preflight(path, ADMIN_ORIGIN)

        assertThat(fromUserSite.statusCode()).isEqualTo(403)
        assertThat(fromUserSite.headers().firstValue(ALLOW_ORIGIN)).isEmpty
        assertThat(fromAdminSite.statusCode()).isEqualTo(200)
        assertThat(fromAdminSite.headers().firstValue(ALLOW_ORIGIN)).hasValue(ADMIN_ORIGIN)
    }

    private fun assertPartnerApiForbidden(headers: Map<String, String>) {
        api.assertRejected(api.send("GET", "/partner/me", headers), 403, "00230")
        api.assertRejected(api.send("GET", "/partner/booking-board", headers), 403, "00230")
        api.assertRejected(api.send("POST", "/partner/bookings", headers, """{"stopIds":[]}"""), 403, "00230")
    }

    private fun preflight(path: String, origin: String) = api.send(
        "OPTIONS",
        path,
        mapOf("Origin" to origin, "Access-Control-Request-Method" to "GET", "Access-Control-Request-Headers" to "x-site"),
    )

    private companion object {

        const val USER_ORIGIN = "http://localhost:3000"
        const val ADMIN_ORIGIN = "http://admin.localhost:3001"
        const val ALLOW_ORIGIN = "Access-Control-Allow-Origin"
    }
}
