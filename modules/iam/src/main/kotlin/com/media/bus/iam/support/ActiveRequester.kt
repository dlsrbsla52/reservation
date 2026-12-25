package com.media.bus.iam.support

import com.media.bus.common.exceptions.BusinessException
import com.media.bus.iam.auth.result.AuthResult
import com.media.bus.iam.member.entity.MemberEntity
import com.media.bus.iam.member.entity.enumerated.MemberStatus
import com.media.bus.iam.member.repository.MemberRepository
import java.util.*

/** 관리자가 바꿀 회원과 요청한 관리자. 두 행 모두 잠겨 있다 */
data class LockedMembers(
    val target: MemberEntity,
    val requester: MemberEntity,
)

/** 대상과 요청자의 행을 ID 순서로 함께 잠그고, 요청자가 지금 활성이 아니면 거절한다. 따로 잠그면 서로 정지하는 두 요청이 교착한다 */
fun MemberRepository.lockWithActiveRequester(requesterId: UUID, targetMemberId: UUID): LockedMembers {
    val members = findAllByIdsForUpdate(setOf(targetMemberId, requesterId)).associateBy { it.id.value }
    val requester = members[requesterId].requireActiveRequester()
    val target = members[targetMemberId] ?: throw BusinessException(AuthResult.MEMBER_NOT_FOUND)

    return LockedMembers(target, requester)
}

/** 요청자의 행을 잠그고, 지금 활성이 아니면 거절한다. 대상 회원이 없는 계정 생성과 역할 권한 변경에 쓴다 */
fun MemberRepository.lockActiveRequester(requesterId: UUID): MemberEntity = findByIdForUpdate(requesterId).requireActiveRequester()

private fun MemberEntity?.requireActiveRequester(): MemberEntity =
    this?.takeIf { it.status == MemberStatus.ACTIVE } ?: throw BusinessException(AuthResult.REQUESTER_NOT_ACTIVE)
