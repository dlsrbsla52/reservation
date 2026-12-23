package com.media.bus.contract.security

import com.media.bus.contract.entity.member.MemberCategory
import com.media.bus.contract.entity.member.MemberType
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

/**
 * ## 파트너 회원 유형
 *
 * 파트너가 관리자로 판정되면 관리자 API가 모두 열리므로, 관리자 사이트에 로그인하되 관리자는 아니라는 규칙을 고정한다.
 */
@DisplayName("파트너 회원 유형")
class PartnerMemberTypeSpecTest {

    @Test
    fun `파트너는 관리자도 일반 회원도 아닌 자기 분류를 가진다`() {
        val partner = MemberType.PARTNER

        assertThat(partner.category).isEqualTo(MemberCategory.PARTNER)
        assertThat(partner.isPartner).isTrue()
        assertThat(listOf(partner.isAdmin, partner.isUser, partner.isBusiness)).containsOnly(false)
        assertThat(MemberType.entries.filter { it.isPartner }).containsExactly(partner)
    }

    @Test
    fun `관리자 사이트는 관리자와 파트너만, 일반 사이트는 나머지만 받는다`() {
        val adminSite = MemberType.entries.filter(LoginSite.ADMIN::accepts)
        val userSite = MemberType.entries.filter(LoginSite.USER::accepts)

        assertThat(adminSite).containsExactlyInAnyOrder(
            MemberType.ADMIN_USER,
            MemberType.ADMIN_MASTER,
            MemberType.ADMIN_DEVELOPER,
            MemberType.PARTNER,
        )
        assertThat(userSite).containsExactlyInAnyOrder(MemberType.MEMBER, MemberType.BUSINESS)
    }
}
