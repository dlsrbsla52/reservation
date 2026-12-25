package com.media.bus.iam.auth.service

import com.media.bus.common.exceptions.ServiceException
import com.media.bus.contract.entity.member.MemberType
import com.media.bus.iam.auth.repository.MemberRoleRepository
import com.media.bus.iam.auth.result.AuthResult
import org.springframework.stereotype.Service
import java.util.*

/** 회원 역할 조회 공통 서비스 */
@Service
class RoleResolutionService(
    private val memberRoleRepository: MemberRoleRepository,
) {

    /** 여러 회원 ID의 MemberType을 1쿼리로 일괄 반환한다. */
    fun resolveTypesForMembers(memberIds: List<UUID>): Map<UUID, MemberType> =
        memberRoleRepository.findRoleMapByMemberIds(memberIds)
            .mapValues { (_, roleName) ->
                MemberType.fromName(roleName) ?: throw ServiceException(AuthResult.ROLE_NOT_FOUND)
            }

    /** 회원 ID로 역할을 조회하여 MemberType을 반환한다. */
    fun resolveMemberType(memberId: UUID): MemberType =
        resolveTypesForMembers(listOf(memberId))[memberId] ?: throw ServiceException(AuthResult.ROLE_NOT_FOUND)
}
