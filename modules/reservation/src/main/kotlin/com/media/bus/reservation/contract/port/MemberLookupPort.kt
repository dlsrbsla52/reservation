package com.media.bus.reservation.contract.port

import java.util.*

/** 계약 흐름이 쓰는 회원 확인 포트 */
interface MemberLookupPort {

    /** 회원이 있는지 확인한다. 없으면 제공 모듈의 예외를 그대로 던진다. */
    fun requireMember(memberId: UUID)
}
