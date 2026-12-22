package com.media.bus.reservation.contracttarget.repository

import com.media.bus.reservation.contracttarget.dto.ContractTargetSearchCondition
import com.media.bus.reservation.contracttarget.entity.ContractTargetEntity
import com.media.bus.reservation.contracttarget.entity.ContractTargetTable
import org.jetbrains.exposed.v1.core.*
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

    /** 이름·주소의 일부나, 하이픈을 뺀 사업자등록번호의 일부로 찾는다 */
    private fun keywordPredicate(keyword: String?): Op<Boolean>? {
        val word = keyword?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val byText = (ContractTargetTable.name like containing(word)) or (ContractTargetTable.address like containing(word))
        val digits = word.replace("-", "")

        if (digits.isEmpty()) return byText

        return byText or (ContractTargetTable.businessNo like containing(digits))
    }

    private fun containing(word: String): LikePattern = LikePattern("%", '\\') + LikePattern.ofLiteral(word) + LikePattern("%", '\\')
}
