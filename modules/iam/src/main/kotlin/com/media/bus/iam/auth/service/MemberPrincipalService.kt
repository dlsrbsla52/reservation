package com.media.bus.iam.auth.service

import com.media.bus.common.entity.common.BaseEnum
import com.media.bus.common.exceptions.BusinessException
import com.media.bus.contract.entity.member.MemberType
import com.media.bus.contract.entity.member.Permission
import com.media.bus.contract.security.LoginSite
import com.media.bus.contract.security.MemberPrincipal
import com.media.bus.iam.auth.repository.RolePermissionRepository
import com.media.bus.iam.auth.result.AuthResult
import com.media.bus.iam.member.entity.MemberEntity
import com.media.bus.iam.member.entity.enumerated.MemberStatus
import com.media.bus.iam.member.repository.MemberRepository
import com.media.bus.iam.partner.repository.SalesAgencyMemberRepository
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.util.*

/** DB의 회원 상태·역할·권한으로 인증 정보를 만드는 서비스 */
@Service
class MemberPrincipalService(
    private val memberRepository: MemberRepository,
    private val roleResolutionService: RoleResolutionService,
    private val rolePermissionRepository: RolePermissionRepository,
    private val salesAgencyMemberRepository: SalesAgencyMemberRepository,
) {

    /** 회원의 인증 정보를 만든다. 거래 중인 회사에 속하지 않은 파트너는 A0049로 거절한다. */
    @Transactional(readOnly = true)
    fun create(
        member: MemberEntity,
        memberType: MemberType,
        site: LoginSite,
    ): MemberPrincipal {
        if (memberType.isPartner && salesAgencyMemberRepository.findTradingAgencyByMemberId(member.id.value) == null) {
            throw BusinessException(AuthResult.PARTNER_NOT_ALLOWED)
        }

        return principalOf(member, memberType, site)
    }

    private fun principalOf(
        member: MemberEntity,
        memberType: MemberType,
        site: LoginSite,
    ) = MemberPrincipal(
        id = member.id.value,
        memberType = memberType,
        emailVerified = member.emailVerified,
        permissions = rolePermissionRepository.findPermissionNamesByRoleName(memberType.name)
            .mapNotNull { BaseEnum.fromName<Permission>(it) }
            .toSet(),
        site = site,
        passwordChangeRequired = member.passwordChangeRequired,
        passwordRevision = member.passwordRevision,
    )

    /** 로그인을 유지해도 되는 회원이면 최신 인증 정보를 돌려준다. 활성 상태가 아니거나 사이트 규칙에 어긋나면 null이다. */
    @Transactional(readOnly = true)
    fun findLoginable(memberId: UUID, site: LoginSite): MemberPrincipal? {
        val member = memberRepository.findById(memberId) ?: return null
        if (member.status != MemberStatus.ACTIVE) return null
        val memberType = roleResolutionService.resolveMemberType(memberId)
        if (!site.accepts(memberType)) return null

        if (memberType.isPartner && salesAgencyMemberRepository.findTradingAgencyByMemberId(memberId) == null) return null

        return principalOf(member, memberType, site)
    }
}
