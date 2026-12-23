package com.media.bus.reservation.contracttarget.repository

import com.media.bus.reservation.contracttarget.dto.ContractTargetSearchCondition
import com.media.bus.reservation.contracttarget.entity.ContractTargetEntity
import com.media.bus.reservation.contracttarget.entity.ContractTargetTable
import org.jetbrains.exposed.v1.core.*
import org.jetbrains.exposed.v1.core.vendors.ForUpdateOption
import org.jetbrains.exposed.v1.core.vendors.H2Dialect
import org.jetbrains.exposed.v1.core.vendors.currentDialect
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.springframework.stereotype.Repository
import org.springframework.transaction.annotation.Propagation
import org.springframework.transaction.annotation.Transactional
import java.util.*

/** 계약 대상 저장소 */
@Repository
class ContractTargetRepository {

    @Transactional(readOnly = true)
    fun findById(id: UUID): ContractTargetEntity? = ContractTargetEntity.find { ContractTargetTable.id eq id }.firstOrNull()

    /** 수정하기 전에 행을 잠근다 */
    @Transactional(propagation = Propagation.MANDATORY)
    fun findByIdForUpdate(id: UUID): ContractTargetEntity? =
        ContractTargetEntity.find { ContractTargetTable.id eq id }.forUpdate().firstOrNull()

    /** 부르는 트랜잭션이 끝날 때까지 다른 트랜잭션이 고치지 못하게 공유 잠금으로 읽는다. 고치는 중이면 끝날 때까지 기다린다. H2에는 FOR SHARE가 없어 FOR UPDATE로 읽는다 */
    @Transactional(propagation = Propagation.MANDATORY)
    fun findByIdForShare(id: UUID): ContractTargetEntity? =
        ContractTargetEntity.find { ContractTargetTable.id eq id }.forUpdate(shareLock()).firstOrNull()

    /** 조건으로 걸러 최근 등록순으로 */
    @Transactional(readOnly = true)
    fun search(
        condition: ContractTargetSearchCondition,
        page: Int,
        size: Int,
    ): List<ContractTargetEntity> =
        ContractTargetEntity.find { searchPredicate(condition) }
            .orderBy(ContractTargetTable.createdAt to SortOrder.DESC, ContractTargetTable.id to SortOrder.DESC)
            .limit(size)
            .offset(start = page.toLong() * size)
            .toList()

    @Transactional(readOnly = true)
    fun count(condition: ContractTargetSearchCondition): Long =
        ContractTargetTable.selectAll().where { searchPredicate(condition) }.count()

    private fun searchPredicate(condition: ContractTargetSearchCondition): Op<Boolean> {
        val conditions = listOfNotNull(
            condition.status?.let { ContractTargetTable.status eq it },
            keywordPredicate(condition.keyword),
        )

        return conditions.reduceOrNull { acc, op -> acc and op } ?: Op.TRUE
    }

    /** 이름·주소의 일부(공백과 영문 대소문자 무시)나, 하이픈을 뺀 사업자등록번호의 일부로 찾는다 */
    private fun keywordPredicate(keyword: String?): Op<Boolean>? {
        val word = keyword?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val pattern = searchForm(stringParam(containing(word).pattern))
        val byText = listOf(searchForm(ContractTargetTable.name), searchForm(ContractTargetTable.address))
            .map { LikeEscapeOp(it, pattern, true, ESCAPE) }
            .compoundOr()
        val digits = word.replace("-", "")

        if (digits.isEmpty()) return byText

        return byText or (ContractTargetTable.businessNo like containing(digits))
    }

    /** 공백(전각 공백·NBSP·탭·줄바꿈)을 모두 빼고 영문을 소문자로 바꾼 모양. 칸과 검색어에 같이 써서 견준다 */
    private fun <T : String?> searchForm(text: Expression<T>): Expression<*> =
        SEARCH_IGNORED.fold<String, Expression<*>>(text.lowerCase()) { acc, space ->
            CustomStringFunction("REPLACE", acc, stringParam(space), stringParam(""))
        }

    private fun shareLock(): ForUpdateOption =
        if (currentDialect is H2Dialect) ForUpdateOption.ForUpdate else ForUpdateOption.PostgreSQL.ForShare

    private fun containing(word: String): LikePattern = LikePattern("%", ESCAPE) + LikePattern.ofLiteral(word, ESCAPE) + LikePattern("%", ESCAPE)

    private companion object {

        const val ESCAPE = '\\'

        val SEARCH_IGNORED = listOf(" ", "\t", "\r", "\n", "\u00A0", "\u3000")
    }
}
