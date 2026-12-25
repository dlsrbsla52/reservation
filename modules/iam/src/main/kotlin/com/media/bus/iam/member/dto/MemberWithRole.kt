package com.media.bus.iam.member.dto

import com.media.bus.common.exceptions.ServiceException
import com.media.bus.contract.entity.member.MemberType
import com.media.bus.iam.auth.result.AuthResult
import com.media.bus.iam.member.entity.MemberEntity
import org.slf4j.Logger
import org.slf4j.LoggerFactory

/** Repository 조회 결과로 회원 엔티티와 역할 이름을 함께 전달하는 내부 전송 객체 */
data class MemberWithRole(
    val member: MemberEntity,
    val roleName: String,
) {

    /** 역할 이름을 회원 유형으로 바꾼다. 모르는 이름이면 역할 데이터가 잘못된 것이라 실패한다 */
    fun memberType(): MemberType = MemberType.fromName(roleName) ?: run {
        log.error("[MemberWithRole] 매핑 불가능한 역할 이름: {}", roleName)
        throw ServiceException(AuthResult.UNKNOWN_ROLE_NAME)
    }

    private companion object {

        val log: Logger = LoggerFactory.getLogger(MemberWithRole::class.java)
    }
}
