package com.media.bus.iam.auth.service

import com.media.bus.common.result.Result
import com.media.bus.common.result.type.CommonResult
import com.media.bus.contract.entity.member.MemberType
import com.media.bus.contract.security.LoginSite
import com.media.bus.contract.security.MemberPrincipal
import com.media.bus.iam.auth.dto.PasswordResetRequest
import com.media.bus.iam.auth.result.AuthResult
import com.media.bus.iam.member.entity.MemberEntity
import com.media.bus.iam.member.entity.enumerated.MemberStatus
import com.media.bus.iam.member.entity.enumerated.MemberStatusAction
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
    private val store = AuthMemberStore(
        memberRepository,
        mockk(),
        mockk(),
        roleResolutionService,
        memberPrincipalService,
    )

    private val memberId = UUID.randomUUID()
    private val credential = MemberCredential(memberId, "hash")
    private val ticket = PasswordResetTicket(memberId, UUID.randomUUID())

    private fun memberOf(
        status: MemberStatus = MemberStatus.ACTIVE,
        memberType: MemberType = MemberType.MEMBER,
        passwordHash: String = "hash",
    ): MemberEntity {
        val member = mockk<MemberEntity>(relaxUnitFun = true)
        every { member.id } returns mockk { every { value } returns memberId }
        every { member.status } returns status
        every { member.password } returns passwordHash
        every { member.passwordRevision } returns ticket.passwordRevision
        every { roleResolutionService.resolveMemberType(memberId) } returns memberType

        return member
    }

    /** 잠그지 않는 조회로만 회원이 나오게 한다. 잠그는 조회를 부르면 스텁이 없어 실패한다 */
    private fun givenUnlocked(member: MemberEntity): MemberEntity = member.also {
        every { memberRepository.findById(memberId) } returns it
    }

    /** 잠그는 조회로만 회원이 나오게 한다. 잠그지 않는 조회를 부르면 스텁이 없어 실패한다 */
    private fun givenLocked(member: MemberEntity): MemberEntity = member.also {
        every { memberRepository.findByIdForUpdate(memberId) } returns it
    }

    private fun assertRejected(result: Result, block: () -> Unit) {
        assertThatThrownBy { block() }.extracting("result").isEqualTo(result)
        verify(exactly = 0) { memberPrincipalService.create(any(), any(), any()) }
    }

    @ParameterizedTest
    @CsvSource("MEMBER, USER", "BUSINESS, USER", "ADMIN_USER, ADMIN", "ADMIN_MASTER, ADMIN")
    fun `계정 유형과 사이트가 맞으면 로그인한다`(memberType: MemberType, site: LoginSite) {
        val member = givenUnlocked(memberOf(memberType = memberType))
        val principal = MemberPrincipal(memberId, memberType, true, emptySet(), site)
        every { memberPrincipalService.create(member, memberType, site) } returns principal

        assertThat(store.createPrincipal(credential, site)).isEqualTo(principal)
    }

    @ParameterizedTest
    @CsvSource("ADMIN_MASTER, USER, ADMIN_SITE_LOGIN_REQUIRED", "BUSINESS, ADMIN, ADMIN_ACCOUNT_REQUIRED")
    fun `계정 유형과 사이트가 다르면 로그인을 거부한다`(
        memberType: MemberType,
        site: LoginSite,
        result: AuthResult,
    ) {
        givenUnlocked(memberOf(memberType = memberType))

        assertRejected(result) { store.createPrincipal(credential, site) }
    }

    @ParameterizedTest
    @CsvSource("ADMIN_MASTER, USER, ADMIN_SITE_LOGIN_REQUIRED", "BUSINESS, ADMIN, ADMIN_ACCOUNT_REQUIRED")
    fun `계정 유형과 사이트가 다르면 재활성화를 거부한다`(
        memberType: MemberType,
        site: LoginSite,
        result: AuthResult,
    ) {
        val inactive = givenLocked(memberOf(status = MemberStatus.INACTIVE, memberType = memberType))

        assertRejected(result) { store.reactivate(credential, site) }
        verify(exactly = 0) { inactive.transition(any(), any(), any()) }
    }

    @Test
    fun `스스로 비활성화한 회원은 다시 활성화하고 본인이 바꾼 것으로 남긴다`() {
        val member = givenLocked(memberOf(status = MemberStatus.INACTIVE))
        val principal = MemberPrincipal(memberId, MemberType.MEMBER, true, emptySet(), LoginSite.USER)
        every { memberPrincipalService.create(member, MemberType.MEMBER, LoginSite.USER) } returns principal

        assertThat(store.reactivate(credential, LoginSite.USER)).isEqualTo(principal)
        verify(exactly = 1) { member.transition(MemberStatusAction.REACTIVATE, any(), member) }
    }

    @ParameterizedTest
    @CsvSource("SUSPENDED, ACCOUNT_SUSPENDED_FAIL", "WITHDRAWN, ACCOUNT_WITHDRAWN_FAIL", "INACTIVE, ACCOUNT_INACTIVE_FAIL")
    fun `활성 상태가 아니면 사유를 알리고 거부한다`(status: MemberStatus, result: CommonResult) {
        givenUnlocked(memberOf(status = status))

        assertRejected(result) { store.createPrincipal(credential, LoginSite.USER) }
    }

    @Test
    fun `활성 상태인 회원은 재활성화할 수 없다`() {
        givenLocked(memberOf())

        assertRejected(CommonResult.ACCOUNT_NOT_INACTIVE_FAIL) { store.reactivate(credential, LoginSite.USER) }
    }

    @Test
    fun `비밀번호를 계산하는 사이에 바뀌었으면 로그인을 거부한다`() {
        givenUnlocked(memberOf(status = MemberStatus.INACTIVE, passwordHash = "changed"))

        assertRejected(CommonResult.BAD_CREDENTIAL_FAIL) { store.createPrincipal(credential, LoginSite.USER) }
    }

    @Test
    fun `비밀번호를 계산하는 사이에 바뀌었으면 재활성화도 변경도 거부한다`() {
        val member = givenLocked(memberOf(status = MemberStatus.INACTIVE, passwordHash = "changed"))

        assertRejected(CommonResult.BAD_CREDENTIAL_FAIL) { store.reactivate(credential, LoginSite.USER) }
        assertRejected(AuthResult.CURRENT_PASSWORD_MISMATCH) { store.changePassword(credential, "new") }
        verify(exactly = 0) { member.changePassword(any()) }
    }

    @Test
    fun `변경과 재설정 모두 회원의 비밀번호를 갱신한다`() {
        val member = givenLocked(memberOf())

        store.changePassword(credential, "new1")
        store.resetPassword(ticket, "new2")

        verifyOrder {
            member.changePassword("new1")
            member.changePassword("new2")
        }
    }

    @Test
    fun `재설정 토큰을 만든 뒤 비밀번호가 바뀌었거나 활성이 아니면 재설정을 거절한다`() {
        val changed = givenLocked(memberOf())
        assertRejected(AuthResult.PASSWORD_RESET_TOKEN_INVALID) {
            store.resetPassword(ticket.copy(passwordRevision = UUID.randomUUID()), "new")
        }
        verify(exactly = 0) { changed.changePassword(any()) }

        val suspended = givenLocked(memberOf(status = MemberStatus.SUSPENDED))
        assertRejected(AuthResult.PASSWORD_RESET_TOKEN_INVALID) { store.resetPassword(ticket, "new") }
        verify(exactly = 0) { suspended.changePassword(any()) }
    }

    @Test
    fun `이메일 인증은 회원을 인증된 상태로 바꾸고 없는 회원이면 거절한다`() {
        val member = givenUnlocked(memberOf())

        store.verifyEmail(memberId)

        verify(exactly = 1) { member.verifyEmail() }
        every { memberRepository.findById(memberId) } returns null
        assertRejected(CommonResult.USER_NOT_FOUND_FAIL) { store.verifyEmail(memberId) }
    }

    @Test
    fun `비밀번호 재설정은 활성 회원만 찾는다`() {
        val member = memberOf()
        every { memberRepository.findByLoginId("user") } returns member
        every { memberRepository.findByLoginId("none") } returns null
        every { memberRepository.findByEmail("user@example.com") } returns member

        assertThat(store.findResettable(PasswordResetRequest(loginId = "user"))).isEqualTo(ticket)
        assertThat(store.findResettable(PasswordResetRequest("none", "user@example.com"))).isEqualTo(ticket)
        assertThat(store.findResettable(PasswordResetRequest(loginId = "none"))).isNull()

        every { member.status } returns MemberStatus.SUSPENDED
        assertThat(store.findResettable(PasswordResetRequest(loginId = "user"))).isNull()
    }
}
