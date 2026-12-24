package com.media.bus.iam.member.facade

import com.media.bus.contract.entity.member.MemberType
import com.media.bus.contract.security.LoginSite
import com.media.bus.contract.security.MemberPrincipal
import com.media.bus.iam.audit.service.AuditLogService
import com.media.bus.iam.auth.service.MemberVerificationStore
import com.media.bus.iam.auth.session.LoginSessionService
import com.media.bus.iam.member.service.MemberService
import io.mockk.Runs
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.verify
import org.assertj.core.api.Assertions.assertThatNoException
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.springframework.data.redis.RedisConnectionFailureException
import java.util.*

@DisplayName("MemberFacade 단위 테스트")
class MemberFacadeTest {

    private val member = MemberPrincipal(UUID.randomUUID(), MemberType.MEMBER, true, emptySet(), LoginSite.USER)
    private val memberService = mockk<MemberService> {
        every { withdraw(member.id) } just Runs
        every { deactivate(member.id, any()) } just Runs
    }
    private val loginSessionService = mockk<LoginSessionService> { every { endAllAfterCommit(member.id, any()) } just Runs }
    private val memberVerificationStore = mockk<MemberVerificationStore> { every { clear(member.id) } just Runs }
    private val auditLogService = mockk<AuditLogService> { every { success(any(), any(), any(), any(), any(), any()) } just Runs }
    private val facade = MemberFacade(memberService, loginSessionService, memberVerificationStore, auditLogService)

    @Test
    fun `탈퇴하면 본인 확인 표시를 지운다`() {
        facade.withdraw(member)

        verify(exactly = 1) { memberVerificationStore.clear(member.id) }
    }

    @Test
    fun `비활성화하면 본인 확인 표시를 지운다`() {
        facade.deactivate(member, "휴식")

        verify(exactly = 1) { memberVerificationStore.clear(member.id) }
    }

    @Test
    fun `본인 확인 표시를 지우지 못해도 탈퇴는 성공한다`() {
        every { memberVerificationStore.clear(member.id) } throws RedisConnectionFailureException("down")

        assertThatNoException().isThrownBy { facade.withdraw(member) }
    }
}
