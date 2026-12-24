package com.media.bus.iam.auth.repository

import com.media.bus.iam.auth.entity.MemberRoleEntity
import com.media.bus.iam.auth.entity.MemberRoleTable
import com.media.bus.iam.auth.entity.RoleTable
import com.media.bus.iam.member.entity.MemberTable
import com.media.bus.iam.member.entity.enumerated.MemberStatus
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.dao.id.EntityID
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.inList
import org.jetbrains.exposed.v1.core.neq
import org.jetbrains.exposed.v1.jdbc.select
import org.springframework.stereotype.Repository
import java.util.*

/** 회원-역할 매핑 Exposed Repository */
@Repository
class MemberRoleRepository {

    /** 회원 ID로 역할 이름 집합을 조회한다 (Role 엔티티 JOIN). */
    fun findRoleNamesByMemberId(memberId: UUID): Set<String> =
        (MemberRoleTable innerJoin RoleTable)
            .select(RoleTable.name)
            .where { MemberRoleTable.memberId eq EntityID(memberId, MemberTable) }
            .map { it[RoleTable.name] }
            .toSet()

    /** 회원 ID로 MemberRole 목록을 조회한다. */
    fun findWithRoleByMemberId(memberId: UUID): List<MemberRoleEntity> =
        MemberRoleEntity.find { MemberRoleTable.memberId eq EntityID(memberId, MemberTable) }
            .toList()

    /** 회원 ID로 MemberRole 단건을 조회한다. */
    fun findByMemberId(memberId: UUID): MemberRoleEntity? =
        MemberRoleEntity.find { MemberRoleTable.memberId eq EntityID(memberId, MemberTable) }
            .firstOrNull()

    /** 그 역할을 가진 활성 회원이 excludedMemberId 말고도 있는지 확인한다. */
    fun existsOtherActiveMember(roleName: String, excludedMemberId: UUID): Boolean =
        (MemberTable innerJoin MemberRoleTable innerJoin RoleTable)
            .select(MemberTable.id)
            .where {
                (RoleTable.name eq roleName) and
                    (MemberTable.status eq MemberStatus.ACTIVE) and
                    (MemberTable.id neq excludedMemberId)
            }
            .limit(1)
            .any()

    /** 여러 회원 ID의 역할 이름을 1쿼리로 일괄 조회한다. */
    fun findRoleMapByMemberIds(memberIds: List<UUID>): Map<UUID, String> {
        if (memberIds.isEmpty()) return emptyMap()

        return (MemberRoleTable innerJoin RoleTable)
            .select(MemberRoleTable.memberId, RoleTable.name)
            .where { MemberRoleTable.memberId inList memberIds.map { EntityID(it, MemberTable) } }
            .associate { it[MemberRoleTable.memberId].value to it[RoleTable.name] }
    }
}
