package com.media.bus.iam.partner.service

import com.media.bus.common.exceptions.BusinessException
import com.media.bus.contract.entity.member.MemberType
import com.media.bus.iam.admin.service.AdminMemberService
import com.media.bus.iam.auth.repository.RoleRepository
import com.media.bus.iam.auth.result.AuthResult
import com.media.bus.iam.member.entity.MemberEntity
import com.media.bus.iam.member.repository.MemberRepository
import com.media.bus.iam.partner.dto.CreatePartnerAccountRequest
import com.media.bus.iam.partner.dto.PartnerAccount
import com.media.bus.iam.partner.entity.SalesAgencyMemberEntity
import com.media.bus.iam.partner.repository.SalesAgencyMemberRepository
import com.media.bus.iam.sales.repository.SalesAgencyRepository
import com.media.bus.iam.support.lockActiveRequester
import com.media.bus.iam.support.lockWithActiveRequester
import com.media.bus.iam.support.requireUnused
import com.media.bus.iam.support.saveWithRole
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.util.*

/** 파트너 회사의 로그인 계정을 만들고 다루는 서비스. 모든 동작은 그 회사의 파트너 계정에만 통한다 */
@Service
class PartnerAccountService(
    private val salesAgencyRepository: SalesAgencyRepository,
    private val salesAgencyMemberRepository: SalesAgencyMemberRepository,
    private val memberRepository: MemberRepository,
    private val roleRepository: RoleRepository,
    private val adminMemberService: AdminMemberService,
) {

    private val log = LoggerFactory.getLogger(javaClass)

    /** 회사의 계정을 만든 순서로 돌려준다 */
    @Transactional(readOnly = true)
    fun findAccounts(agencyId: UUID): List<PartnerAccount> {
        requireAgency(agencyId)
        val links = salesAgencyMemberRepository.findByAgencyId(agencyId)
        val members = memberRepository.findAllByIds(links.map { it.memberId }).associateBy { it.id.value }

        return links.mapNotNull { link -> members[link.memberId]?.let(::toAccount) }
    }

    /** 첫 로그인 때 비밀번호를 바꿔야 하는 상태로 계정을 만들어 회사에 연결한다. 기본 수수료 행은 만들지 않는다 */
    @Transactional
    fun create(
        adminId: UUID,
        agencyId: UUID,
        request: CreatePartnerAccountRequest,
        encodedPassword: String,
    ): PartnerAccount {
        memberRepository.lockActiveRequester(adminId)
        requireAgency(agencyId)
        memberRepository.requireUnused(request.loginId, request.email)

        val member = MemberEntity.createAdmin(request.loginId, encodedPassword, request.email, request.phoneNumber, request.memberName)
        roleRepository.saveWithRole(member, MemberType.PARTNER)
        SalesAgencyMemberEntity.create(agencyId, member.id.value, adminId)

        log.info("[PartnerAccountService.create] 파트너 계정 생성 완료. memberId={}, agencyId={}", member.id.value, agencyId)

        return toAccount(member)
    }

    /** 임시 비밀번호로 바꾸고 다음 로그인 때 변경을 강제한다. 정지 상태는 그대로 둔다 */
    @Transactional
    fun reissuePassword(
        adminId: UUID,
        agencyId: UUID,
        memberId: UUID,
        encodedPassword: String,
    ) {
        requireAccount(agencyId, memberId)
        val member = memberRepository.lockWithActiveRequester(adminId, memberId).target
        member.reissuePassword(encodedPassword)

        log.info("[PartnerAccountService.reissuePassword] 임시 비밀번호 발급 완료. memberId={}", memberId)
    }

    @Transactional
    fun suspend(
        adminId: UUID,
        agencyId: UUID,
        memberId: UUID,
        reason: String,
    ) {
        requireAccount(agencyId, memberId)
        adminMemberService.suspendMember(adminId, memberId, reason)
    }

    @Transactional
    fun unsuspend(
        adminId: UUID,
        agencyId: UUID,
        memberId: UUID,
        reason: String,
    ) {
        requireAccount(agencyId, memberId)
        adminMemberService.unsuspendMember(adminId, memberId, reason)
    }

    /** 이 회사의 파트너 계정이고 요청자가 활성인지 확인한다. 세션은 부른 Facade가 커밋 뒤에 끝낸다 */
    @Transactional
    fun requireLogoutAllowed(
        adminId: UUID,
        agencyId: UUID,
        memberId: UUID,
    ) {
        requireAccount(agencyId, memberId)
        adminMemberService.requireLogoutAllowed(adminId, memberId)
    }

    private fun requireAgency(agencyId: UUID) {
        salesAgencyRepository.findById(agencyId) ?: throw BusinessException(AuthResult.SALES_AGENCY_NOT_FOUND)
    }

    /** 회사가 있고 그 회사의 파트너 계정이어야 한다. 아니면 관리자와 다른 회사 계정도 같은 A0051이다 */
    private fun requireAccount(agencyId: UUID, memberId: UUID) {
        requireAgency(agencyId)
        salesAgencyMemberRepository.findByAgencyIdAndMemberId(agencyId, memberId)
            ?: throw BusinessException(AuthResult.PARTNER_ACCOUNT_NOT_FOUND)
    }

    private fun toAccount(member: MemberEntity) = PartnerAccount(
        memberId = member.id.value,
        loginId = member.loginId,
        memberName = member.memberName,
        email = member.email,
        phoneNumber = member.phoneNumber,
        status = member.status,
        passwordChangeRequired = member.passwordChangeRequired,
        createdAt = member.createdAt,
    )
}
