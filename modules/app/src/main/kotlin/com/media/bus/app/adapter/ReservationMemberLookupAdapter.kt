package com.media.bus.app.adapter

import com.media.bus.iam.member.service.MemberService
import com.media.bus.reservation.contract.port.MemberLookupPort
import org.springframework.stereotype.Component
import java.util.*

/** reservation → iam 회원 확인 어댑터 */
@Component
class ReservationMemberLookupAdapter(
    private val memberService: MemberService,
) : MemberLookupPort {

    override fun requireMember(memberId: UUID) {
        callProvider { memberService.findByMemberId(memberId.toString()) }
    }
}
