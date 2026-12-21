package com.media.bus.iam.partner.facade

import com.media.bus.iam.partner.dto.CreatePartnerAccountRequest
import com.media.bus.iam.partner.dto.PartnerAccount
import java.util.*

/** 파트너 계정 관리 Facade. 비밀번호 계산과 감사 기록은 트랜잭션 밖에서 한다 */
class PartnerAccountFacade {

    fun findAccounts(agencyId: UUID): List<PartnerAccount> = TODO()

    /** 비밀번호를 바꿔야 하는 상태로 계정을 만들어 회사에 연결한다 */
    fun create(
        adminId: UUID,
        agencyId: UUID,
        request: CreatePartnerAccountRequest,
    ): PartnerAccount = TODO()

    /** 임시 비밀번호로 바꾸고 모든 세션을 끝낸다. 이 회사의 파트너 계정이 아니면 A0051이다 */
    fun reissuePassword(
        adminId: UUID,
        agencyId: UUID,
        memberId: UUID,
        password: String,
    ): Unit = TODO()

    fun suspend(
        adminId: UUID,
        agencyId: UUID,
        memberId: UUID,
        reason: String,
    ): Unit = TODO()

    fun unsuspend(
        adminId: UUID,
        agencyId: UUID,
        memberId: UUID,
        reason: String,
    ): Unit = TODO()

    fun logout(
        adminId: UUID,
        agencyId: UUID,
        memberId: UUID,
    ): Unit = TODO()
}
