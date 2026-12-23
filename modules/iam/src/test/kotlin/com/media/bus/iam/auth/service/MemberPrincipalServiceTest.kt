package com.media.bus.iam.auth.service

import com.media.bus.contract.entity.member.MemberType
import com.media.bus.contract.entity.member.Permission
import com.media.bus.contract.security.LoginSite
import com.media.bus.contract.security.MemberPrincipal
import com.media.bus.iam.auth.repository.RolePermissionRepository
import com.media.bus.iam.member.entity.MemberEntity
import com.media.bus.iam.member.entity.enumerated.MemberStatus
import com.media.bus.iam.member.repository.MemberRepository
import com.media.bus.iam.partner.repository.SalesAgencyMemberRepository
import io.mockk.every
import io.mockk.mockk
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.EnumSource
import java.util.*

@DisplayName("MemberPrincipalService 단위 테스트")
class MemberPrincipalServiceTest {

    private val memberRepository = mockk<MemberRepository>()
    private val roleResolutionService = mockk<RoleResolutionService>()
    private val rolePermissionRepository = mockk<RolePermissionRepository>()
    private val salesAgencyMemberRepository = mockk<SalesAgencyMemberRepository>()
    private val service = MemberPrincipalService(memberRepository, roleResolutionService, rolePermissionRepository, salesAgencyMemberRepository)

    private val memberId = UUID.randomUUID()

    private fun givenMember(status: MemberStatus, memberType: MemberType) {
        val member = mockk<MemberEntity>()
        every { member.id.value } returns memberId
        every { member.status } returns status
        every { member.emailVerified } returns true
        every { member.passwordRevision } returns UUID(0, 0)
        every { member.passwordChangeRequired } returns true
        every { memberRepository.findById(memberId) } returns member
        every { roleResolutionService.resolveMemberType(memberId) } returns memberType
        every { rolePermissionRepository.findPermissionNamesByRoleName(memberType.name) } returns setOf("READ", "UNKNOWN")
    }

    @Test
    fun `활성 회원이면 DB의 역할과 권한으로 인증 정보를 만들고 모르는 권한은 뺀다`() {
        givenMember(MemberStatus.ACTIVE, MemberType.ADMIN_USER)

        assertThat(service.findLoginable(memberId, LoginSite.ADMIN))
            .isEqualTo(
                MemberPrincipal(
                    memberId,
                    MemberType.ADMIN_USER,
                    true,
                    setOf(Permission.READ),
                    LoginSite.ADMIN,
                    passwordChangeRequired = true,
                ),
            )
    }

    @ParameterizedTest
    @EnumSource(MemberStatus::class, names = ["ACTIVE"], mode = EnumSource.Mode.EXCLUDE)
    fun `활성 상태가 아닌 회원은 로그인을 유지할 수 없다`(status: MemberStatus) {
        givenMember(status, MemberType.MEMBER)

        assertThat(service.findLoginable(memberId, LoginSite.USER)).isNull()
    }

    @ParameterizedTest
    @CsvSource("ADMIN_MASTER,USER", "MEMBER,ADMIN", "BUSINESS,ADMIN")
    fun `역할이 바뀌어 사이트 규칙에 어긋나면 로그인을 유지할 수 없다`(memberType: MemberType, site: LoginSite) {
        givenMember(MemberStatus.ACTIVE, memberType)

        assertThat(service.findLoginable(memberId, site)).isNull()
    }

    @Test
    fun `없는 회원은 로그인을 유지할 수 없다`() {
        every { memberRepository.findById(memberId) } returns null

        assertThat(service.findLoginable(memberId, LoginSite.USER)).isNull()
    }
}
