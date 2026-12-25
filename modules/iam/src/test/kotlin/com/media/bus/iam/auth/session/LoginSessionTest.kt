package com.media.bus.iam.auth.session

import com.media.bus.contract.entity.member.MemberType
import com.media.bus.contract.entity.member.Permission
import com.media.bus.contract.security.LoginSite
import com.media.bus.contract.security.MemberPrincipal
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import java.time.Instant
import java.util.*

@DisplayName("LoginSession 저장·복원 테스트")
class LoginSessionTest {

    private val principal = MemberPrincipal(
        id = UUID.fromString("11111111-2222-4333-8444-555555555555"),
        memberType = MemberType.ADMIN_DEVELOPER,
        emailVerified = true,
        permissions = setOf(Permission.READ, Permission.WRITE),
        site = LoginSite.ADMIN,
        passwordChangeRequired = true,
        passwordRevision = UUID.fromString("66666666-7777-4888-9999-aaaaaaaaaaaa"),
    )

    private val login = LoginSession(
        principal = principal,
        displayId = "display-1",
        deviceInfo = "Chrome",
        ip = "203.0.113.10",
        expiresAt = Instant.ofEpochMilli(1_800_000_000_123),
        checkedAt = Instant.ofEpochMilli(1_790_000_000_456),
    )

    private fun restore(login: LoginSession): LoginSession? {
        val attributes = login.toAttributes()

        return LoginSession.from { attributes[it] }
    }

    /** 데이터 클래스의 주 생성자 값을 componentN 이름별로 읽는다. */
    private fun components(value: Any): Map<String, Any?> =
        value.javaClass.methods
            .filter { it.name.matches(Regex("component\\d+")) }
            .associate { it.name to it.invoke(value) }

    @Test
    fun `모든 필드를 채운 로그인 정보는 저장했다가 읽어도 같다`() {
        assertThat(restore(login)).isEqualTo(login)
    }

    @Test
    fun `이메일을 인증하지 않은 회원도 저장했다가 읽으면 같다`() {
        val unverified = login.copy(principal = principal.copy(emailVerified = false))

        assertThat(restore(unverified)).isEqualTo(unverified)
    }

    @Test
    fun `기기 정보와 IP가 없어도 저장했다가 읽으면 같다`() {
        val withoutClient = login.copy(deviceInfo = null, ip = null)

        assertThat(restore(withoutClient)).isEqualTo(withoutClient)
    }

    @Test
    fun `왕복 테스트의 회원 정보는 모든 필드가 기본값과 다르다`() {
        val defaults = components(
            MemberPrincipal(
                id = UUID(0, 0),
                memberType = MemberType.MEMBER,
                emailVerified = false,
                permissions = emptySet(),
                site = LoginSite.USER,
            ),
        )
        val sameAsDefault = components(principal).filter { (name, value) -> value == defaults[name] }.keys

        assertThat(defaults).isNotEmpty()
        assertThat(sameAsDefault)
            .describedAs("기본값 그대로라 저장 누락을 잡지 못하는 필드. 위의 principal에 기본값이 아닌 값을 넣는다")
            .isEmpty()
    }
}
