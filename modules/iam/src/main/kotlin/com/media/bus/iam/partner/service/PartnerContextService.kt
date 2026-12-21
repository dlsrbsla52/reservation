package com.media.bus.iam.partner.service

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
class PartnerContextService {

    /** 거래 중인 회사에 속한 파트너가 아니면 A0049로 거절한다 */
    fun require(memberId: UUID): PartnerContext = TODO()

    /** 회원들의 이름을 한 번에 돌려준다. 없는 회원은 빠진다 */
    fun findNames(memberIds: Collection<UUID>): Map<UUID, String> = TODO()
}
