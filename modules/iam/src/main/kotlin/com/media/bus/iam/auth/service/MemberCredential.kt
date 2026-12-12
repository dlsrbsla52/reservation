package com.media.bus.iam.auth.service

import java.util.*

/** 트랜잭션 밖에서 비밀번호를 확인하는 데 필요한 회원 값. 해시가 로그에 찍히지 않게 data class로 만들지 않는다. */
class MemberCredential(
    val memberId: UUID,
    val passwordHash: String,
)
