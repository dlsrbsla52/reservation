package com.media.bus.app.security

import com.media.bus.app.support.PartnerApiFixture
import com.media.bus.app.support.PartnerApiTestConfig
import com.media.bus.app.web.BusAppContextTest
import com.media.bus.app.web.siteHeader
import com.media.bus.contract.entity.member.MemberType
import com.media.bus.contract.security.LoginSite
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.context.annotation.Import

/** 화면이 로그인 직후 비밀번호 변경 화면으로 보낼 수 있게 내 정보가 변경 필요 여부를 알려 주는지 확인한다 */
@BusAppContextTest
@Import(PartnerApiTestConfig::class)
@DisplayName("내 정보의 비밀번호 변경 필요 여부")
class MyInfoPasswordChangeSpecTest {

    @Autowired
    private lateinit var api: PartnerApiFixture

    @BeforeEach
    fun setUp() = api.prepareTables()

    @ParameterizedTest
    @CsvSource("MEMBER, USER, true", "MEMBER, USER, false", "ADMIN_USER, ADMIN, true", "ADMIN_USER, ADMIN, false")
    fun `내 정보는 비밀번호를 바꿔야 하는 회원인지 알려 준다`(
        type: MemberType,
        site: LoginSite,
        required: Boolean,
    ) {
        val member = api.saveMember(type, passwordChangeRequired = required)
        val login = api.requestLogIn(member.loginId, member.password, site)
        val cookie = login.headers().firstValue("Set-Cookie").orElseThrow().substringBefore(';')

        val response = api.send("GET", "/member/me", siteHeader(site) + ("Cookie" to cookie))

        api.assertSuccess(response)
        val value = api.data(response).path("passwordChangeRequired")
        assertThat(value.isBoolean).isTrue()
        assertThat(value.asBoolean()).isEqualTo(required)
    }
}
