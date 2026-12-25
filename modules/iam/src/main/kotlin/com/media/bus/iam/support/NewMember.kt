package com.media.bus.iam.support

import com.media.bus.common.exceptions.BusinessException
import com.media.bus.common.exceptions.ServiceException
import com.media.bus.common.persistence.SQLSTATE_UNIQUE_VIOLATION
import com.media.bus.common.persistence.flushTranslating
import com.media.bus.common.result.type.CommonResult
import com.media.bus.contract.entity.member.MemberType
import com.media.bus.iam.auth.entity.MemberRoleEntity
import com.media.bus.iam.auth.repository.RoleRepository
import com.media.bus.iam.auth.result.AuthResult
import com.media.bus.iam.member.entity.MemberEntity
import com.media.bus.iam.member.repository.MemberRepository

private const val MEMBER_EMAIL_CONSTRAINT = "uq_member_email"

/** 아이디나 이메일이 이미 쓰이고 있으면 거절한다 */
fun MemberRepository.requireUnused(loginId: String, email: String) {
    if (existsByLoginId(loginId)) throw BusinessException(CommonResult.DUPLICATE_USERNAME_FAIL)
    if (existsByEmail(email)) throw BusinessException(CommonResult.DUPLICATE_EMAIL_FAIL)
}

/** 새 회원의 저장을 확정하고 그 유형의 역할을 연결한다 */
fun RoleRepository.saveWithRole(member: MemberEntity, memberType: MemberType) {
    flushNewMember()
    val role = findByName(memberType.name) ?: throw ServiceException(AuthResult.ROLE_NOT_FOUND)
    MemberRoleEntity.create(member, role)
}

/** 중복 검사와 저장 사이에 같은 이메일이 먼저 저장됐으면 00251, 같은 아이디면 00250으로 알린다 */
private fun flushNewMember() = flushTranslating(SQLSTATE_UNIQUE_VIOLATION) { e ->
    BusinessException(
        if (e.message.orEmpty().contains(MEMBER_EMAIL_CONSTRAINT, ignoreCase = true)) {
            CommonResult.DUPLICATE_EMAIL_FAIL
        } else {
            CommonResult.DUPLICATE_USERNAME_FAIL
        },
    )
}
