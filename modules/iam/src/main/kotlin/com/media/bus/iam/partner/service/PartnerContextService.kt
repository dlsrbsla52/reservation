package com.media.bus.iam.partner.service

import com.media.bus.common.exceptions.BusinessException
import com.media.bus.iam.auth.result.AuthResult
import com.media.bus.iam.member.repository.MemberRepository
import com.media.bus.iam.partner.repository.SalesAgencyMemberRepository
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.util.*

/** 로그인한 파트너와 거래 중인 회사 */
data class PartnerContext(
    val memberId: UUID,
    val loginId: String,
    val memberName: String,
    val agencyId: UUID,
    val agencyName: String,
)

/** 파트너가 속한 회사를 확인하는 서비스 */
@Service
class PartnerContextService(
    private val salesAgencyMemberRepository: SalesAgencyMemberRepository,
    private val memberRepository: MemberRepository,
) {

    /** 거래 중인 회사에 속한 파트너가 아니면 A0049로 거절한다 */
    @Transactional(readOnly = true)
    fun require(memberId: UUID): PartnerContext {
        val agency = salesAgencyMemberRepository.findTradingAgencyByMemberId(memberId)
            ?: throw BusinessException(AuthResult.PARTNER_NOT_ALLOWED)
        val member = memberRepository.findById(memberId) ?: throw BusinessException(AuthResult.PARTNER_NOT_ALLOWED)

        return PartnerContext(memberId, member.loginId, member.memberName, agency.id.value, agency.name)
    }

    /** 회원들의 이름을 한 번에 돌려준다. 없는 회원은 빠진다 */
    @Transactional(readOnly = true)
    fun findNames(memberIds: Collection<UUID>): Map<UUID, String> =
        if (memberIds.isEmpty()) emptyMap() else memberRepository.findNamesByIds(memberIds.toSet())
}
