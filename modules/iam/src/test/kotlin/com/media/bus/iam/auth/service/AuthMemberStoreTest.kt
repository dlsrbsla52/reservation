package com.media.bus.iam.auth.service

import com.media.bus.common.result.Result
import com.media.bus.common.result.type.CommonResult
import com.media.bus.contract.entity.member.MemberType
import com.media.bus.contract.security.LoginSite
import com.media.bus.contract.security.MemberPrincipal
import com.media.bus.iam.auth.dto.PasswordResetRequest
import com.media.bus.iam.auth.result.AuthResult
import com.media.bus.iam.auth.session.LoginSessionService
import com.media.bus.iam.member.entity.MemberEntity
import com.media.bus.iam.member.entity.enumerated.MemberStatus
import com.media.bus.iam.member.repository.MemberRepository
import io.mockk.*
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import java.util.*

@DisplayName("AuthMemberStore 단위 테스트")
class AuthMemberStoreTest {

    private val memberRepository = mockk<MemberRepository>()
    private val roleResolutionService = mockk<RoleResolutionService>()
    private val memberPrincipalService = mockk<MemberPrincipalService>()
    private val loginSessionService = mockk<LoginSessionService>(relaxed = true)
    private val store = AuthMemberStore(
        memberRepository, mockk(), mockk(), roleResolutionService, memberPrincipalService, loginSessionService,
    )

    private val memberId = UUID.randomUUID()
    private val credential = MemberCredential(memberId, "hash")

    private fun givenMember(
        status: MemberStatus = MemberStatus.ACTIVE,
        memberType: MemberType = MemberType.MEMBER,
        passwordHash: String = "hash",
    ): MemberEntity {
        val member = mockk<MemberEntity>(relaxed = true)
        every { member.id } returns mockk { every { value } returns memberId }
        every { member.status } returns status
        every { member.password } returns passwordHash
        every { memberRepository.findById(memberId) } returns member
        every { roleResolutionService.resolveMemberType(memberId) } returns memberType
        return member
    }

    private fun assertRejected(result: Result, block: () -> Unit) {
        assertThatThrownBy { block() }.extracting("result").isEqualTo(result)
        verify(exactly = 0) { memberPrincipalService.create(any(), any(), any()) }
    }

    @ParameterizedTest
    @CsvSource("MEMBER, USER", "BUSINESS, USER", "ADMIN_USER, ADMIN", "ADMIN_MASTER, ADMIN")
    fun `계정 유형과 사이트가 맞으면 로그인한다`(memberType: MemberType, site: LoginSite) {
        val member = givenMember(memberType = memberType)
        val principal = MemberPrincipal(memberId, memberType, true, emptySet(), site)
        every { memberPrincipalService.create(member, memberType, site) } returns principal

        assertThat(store.createPrincipal(credential, site)).isEqualTo(principal)
    }

    @ParameterizedTest
    @CsvSource("ADMIN_MASTER, USER, ADMIN_SITE_LOGIN_REQUIRED", "BUSINESS, ADMIN, ADMIN_ACCOUNT_REQUIRED")
    fun `계정 유형과 사이트가 다르면 로그인도 재활성화도 거부한다`(memberType: MemberType, site: LoginSite, result: AuthResult) {
        givenMember(memberType = memberType)
        assertRejected(result) { store.createPrincipal(credential, site) }

        val inactive = givenMember(status = MemberStatus.INACTIVE, memberType = memberType)
        assertRejected(result) { store.reactivate(credential, site) }
        verify(exactly = 0) { inactive.reactivate() }
    }

    @ParameterizedTest
    @CsvSource("SUSPENDED, ACCOUNT_SUSPENDED_FAIL", "WITHDRAWN, ACCOUNT_WITHDRAWN_FAIL", "INACTIVE, ACCOUNT_INACTIVE_FAIL")
    fun `활성 상태가 아니면 사유를 알리고 거부한다`(status: MemberStatus, result: CommonResult) {
        givenMember(status = status)

        assertRejected(result) { store.createPrincipal(credential, LoginSite.USER) }
    }

    @Test
    fun `활성 상태인 회원은 재활성화할 수 없다`() {
        givenMember()

        assertRejected(CommonResult.ACCOUNT_NOT_INACTIVE_FAIL) { store.reactivate(credential, LoginSite.USER) }
    }

    @Test
    fun `비밀번호를 계산하는 사이에 바뀌었으면 로그인도 재활성화도 변경도 거부한다`() {
        val member = givenMember(status = MemberStatus.INACTIVE, passwordHash = "changed")

        assertRejected(CommonResult.BAD_CREDENTIAL_FAIL) { store.createPrincipal(credential, LoginSite.USER) }
        assertRejected(CommonResult.BAD_CREDENTIAL_FAIL) { store.reactivate(credential, LoginSite.USER) }
        assertRejected(AuthResult.CURRENT_PASSWORD_MISMATCH) { store.changePassword(credential, "new") }
        verify(exactly = 0) { member.changePassword(any()) }
    }

    @Test
    fun `비밀번호를 바꾸면 모든 기기에서 로그아웃시킨다`() {
        val member = givenMember()

        store.changePassword(credential, "new1")
        store.resetPassword(memberId, "new2")

        verifyOrder {
            member.changePassword("new1")
            member.changePassword("new2")
        }
        verify(exactly = 2) { loginSessionService.endAll(memberId) }
    }

    @Test
    fun `비밀번호 재설정은 활성 회원만 찾는다`() {
        val member = givenMember()
        every { memberRepository.findByLoginId("user") } returns member
        every { memberRepository.findByLoginId("none") } returns null
        every { memberRepository.findByEmail("user@example.com") } returns member

        assertThat(store.findResettableMemberId(PasswordResetRequest(loginId = "user"))).isEqualTo(memberId)
        assertThat(store.findResettableMemberId(PasswordResetRequest("none", "user@example.com"))).isEqualTo(memberId)
        assertThat(store.findResettableMemberId(PasswordResetRequest(loginId = "none"))).isNull()

        every { member.status } returns MemberStatus.SUSPENDED
        assertThat(store.findResettableMemberId(PasswordResetRequest(loginId = "user"))).isNull()
    }
}
