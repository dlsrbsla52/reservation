package com.media.bus.iam.member.repository

import com.media.bus.common.persistence.containsPattern
import com.media.bus.common.persistence.startsWithPattern
import com.media.bus.iam.auth.entity.MemberRoleTable
import com.media.bus.iam.auth.entity.RoleTable
import com.media.bus.iam.member.dto.FindMeRequest
import com.media.bus.iam.member.dto.MemberSearchCondition
import com.media.bus.iam.member.dto.MemberWithRole
import com.media.bus.iam.member.entity.MemberEntity
import com.media.bus.iam.member.entity.MemberTable
import com.media.bus.iam.member.entity.enumerated.MemberStatus
import com.media.bus.iam.support.normalizeEmail
import com.media.bus.iam.support.pickByEmail
import org.jetbrains.exposed.v1.core.*
import org.jetbrains.exposed.v1.jdbc.select
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.springframework.stereotype.Repository
import java.util.*

/** 회원 Exposed Repository */
@Repository
class MemberRepository {

    fun findById(id: UUID): MemberEntity? = MemberEntity.findById(id)

    /** 회원 행을 잠그고 읽는다. 잠금 순서는 회원 행 → 최고 관리자 역할 행이다. 먼저 읽은 회원이어도 잠근 뒤의 값으로 바뀌지만, 잠그기 전에 꺼내 둔 값은 옛 값이다 */
    fun findByIdForUpdate(id: UUID): MemberEntity? =
        MemberEntity.find { MemberTable.id eq id }.forUpdate().firstOrNull()

    /** 회원 행 여러 개를 ID 오름차순으로 잠그고 읽는다. 하나씩 잠그면 서로 정지하는 두 요청이 교착한다 */
    fun findAllByIdsForUpdate(ids: Set<UUID>): List<MemberEntity> =
        MemberEntity.find { MemberTable.id inList ids }
            .orderBy(MemberTable.id to SortOrder.ASC)
            .forUpdate()
            .toList()

    /** 로그인 아이디로 회원 조회. 로그인 및 중복 검사에 사용한다. */
    fun findByLoginId(loginId: String): MemberEntity? =
        MemberEntity.find { MemberTable.loginId eq loginId }.firstOrNull()

    /** 이메일로 회원을 찾는다. 대소문자만 다른 회원이 여럿이면 [pickByEmail]로 고른다 */
    fun findByEmail(email: String): MemberEntity? =
        pickByEmail(MemberEntity.find { sameEmail(email) }.toList(), email) { it.email }

    /** 로그인 아이디 존재 여부 확인. 회원가입 시 중복 아이디 검증에 사용한다. */
    fun existsByLoginId(loginId: String): Boolean =
        MemberTable.selectAll().where { MemberTable.loginId eq loginId }.count() > 0

    /** 대소문자와 앞뒤 공백을 무시하고 같은 이메일이 있는지 확인한다. 회원가입 시 중복 이메일 검증에 사용한다. */
    fun existsByEmail(email: String): Boolean =
        MemberTable.selectAll().where { sameEmail(email) }.count() > 0

    /** 회원이 아이디를 분실했을 경우 회원 조회. 이메일 조건이 있으면 [findByEmail]과 같은 규칙으로 고른다 */
    fun findMe(request: FindMeRequest): MemberEntity? {
        var condition = (MemberTable.memberName eq request.memberName) and
            (MemberTable.status inList listOf(MemberStatus.ACTIVE, MemberStatus.INACTIVE))
        request.phoneNumber?.let { condition = condition and (MemberTable.phoneNumber eq it) }
        request.email?.let { condition = condition and sameEmail(it) }

        val found = MemberEntity.find { condition }

        return if (request.email == null) found.firstOrNull() else pickByEmail(found.toList(), request.email) { it.email }
    }

    /** 회원을 한 번에 읽는다. 없는 회원은 빠진다 */
    fun findAllByIds(ids: Collection<UUID>): List<MemberEntity> =
        if (ids.isEmpty()) emptyList() else MemberEntity.find { MemberTable.id inList ids }.toList()

    /** 회원 이름을 한 번에 읽는다. 없는 회원은 빠진다 */
    fun findNamesByIds(ids: Collection<UUID>): Map<UUID, String> =
        MemberTable.select(MemberTable.id, MemberTable.memberName)
            .where { MemberTable.id inList ids }
            .associate { it[MemberTable.id].value to it[MemberTable.memberName] }

    /** 전체 회원 수 조회 */
    fun count(): Long = MemberTable.selectAll().count()

    /** 오프셋 기반 페이지네이션으로 회원 목록 조회 (생성일 내림차순) */
    fun findAllPaged(page: Int, size: Int): List<MemberEntity> =
        MemberTable.selectAll()
            .orderBy(MemberTable.createdAt to SortOrder.DESC, MemberTable.id to SortOrder.DESC)
            .limit(size)
            .offset(page.toLong() * size)
            .map { MemberEntity.wrapRow(it) }

    /** loginId, email, memberName 키워드 검색(전방 일치 LIKE). 이메일만 대소문자를 무시한다. 최근 가입한 순서로 100건까지만 준다. */
    fun searchByKeyword(keyword: String): List<MemberWithRole> =
        (MemberTable innerJoin MemberRoleTable innerJoin RoleTable)
            .selectAll()
            .where { matchesKeyword(keyword, ::startsWithPattern) }
            .orderBy(MemberTable.createdAt to SortOrder.DESC)
            .limit(MAX_KEYWORD_RESULTS)
            .map { MemberWithRole(MemberEntity.wrapRow(it), it[RoleTable.name]) }

    /** 조건 + 역할 필터로 회원을 페이지 조회한다. extra는 호출한 기능이 더하는 회원 조건이다. */
    fun searchByCondition(
        condition: MemberSearchCondition,
        roleNames: Set<String>,
        extra: Op<Boolean>? = null,
    ): List<MemberWithRole> {
        if (roleNames.isEmpty()) return emptyList()

        return (MemberTable innerJoin MemberRoleTable innerJoin RoleTable)
            .selectAll()
            .where { buildSearchPredicate(condition, roleNames, extra) }
            .orderBy(MemberTable.createdAt to SortOrder.DESC, MemberTable.id to SortOrder.DESC)
            .limit(condition.size)
            .offset((condition.page.toLong() * condition.size))
            .map { MemberWithRole(MemberEntity.wrapRow(it), it[RoleTable.name]) }
    }

    /** [searchByCondition] 와 동일 조건의 전체 건수. 페이지네이션 메타용. */
    fun countByCondition(
        condition: MemberSearchCondition,
        roleNames: Set<String>,
        extra: Op<Boolean>? = null,
    ): Long {
        if (roleNames.isEmpty()) return 0L

        return (MemberTable innerJoin MemberRoleTable innerJoin RoleTable)
            .selectAll()
            .where { buildSearchPredicate(condition, roleNames, extra) }
            .count()
    }

    /** 동적 검색 술어 빌더. */
    private fun buildSearchPredicate(
        condition: MemberSearchCondition,
        roleNames: Set<String>,
        extra: Op<Boolean>?,
    ): Op<Boolean> {
        var predicate: Op<Boolean> = RoleTable.name inList roleNames

        condition.keyword?.trim()?.takeIf { it.isNotEmpty() }?.let { keyword ->
            predicate = predicate and matchesKeyword(keyword, ::containsPattern)
        }
        condition.status?.let { predicate = predicate and (MemberTable.status eq it) }
        condition.businessNumber?.trim()?.takeIf { it.isNotEmpty() }?.let { predicate = predicate and (MemberTable.businessNumber eq it) }
        condition.createdFrom?.let { predicate = predicate and (MemberTable.createdAt greaterEq it) }
        condition.createdTo?.let { predicate = predicate and (MemberTable.createdAt lessEq it) }
        extra?.let { predicate = predicate and it }

        return predicate
    }

    /** 아이디·이름은 글자 그대로, 이메일은 대소문자를 무시하고 검색어와 맞춘다 */
    private fun matchesKeyword(keyword: String, patternOf: (String) -> LikePattern): Op<Boolean> {
        val pattern = patternOf(keyword)
        val emailPattern = patternOf(keyword.lowercase(Locale.ROOT))

        return (MemberTable.loginId like pattern) or
            (MemberTable.email.lowerCase() like emailPattern) or
            (MemberTable.memberName like pattern)
    }

    private fun sameEmail(email: String): Op<Boolean> = MemberTable.email.lowerCase() eq normalizeEmail(email)

    private companion object {

        const val MAX_KEYWORD_RESULTS = 100
    }
}
