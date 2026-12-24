package com.media.bus.reservation.contract.repository

import com.media.bus.reservation.contract.entity.*
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.dao.id.EntityID
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.inList
import org.jetbrains.exposed.v1.core.lessEq
import org.jetbrains.exposed.v1.jdbc.deleteWhere
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.springframework.stereotype.Repository
import org.springframework.transaction.annotation.Propagation
import org.springframework.transaction.annotation.Transactional
import java.time.LocalDate
import java.util.*

/** 계약 판매 조건 판 저장소 */
@Repository
class ContractPricingPolicyRepository {

    /** 기준일에 적용되는 판(적용 시작일이 기준일 이하인 가장 늦은 판)을 찾는다. */
    @Transactional(readOnly = true)
    fun findEffectiveOn(date: LocalDate): ContractPricingPolicyEntity? =
        ContractPricingPolicyEntity.find { ContractPricingPolicyTable.effectiveFrom lessEq date }
            .orderBy(ContractPricingPolicyTable.effectiveFrom to SortOrder.DESC)
            .limit(1)
            .firstOrNull()

    /** 모든 판을 적용 시작일이 늦은 순으로 조회한다. */
    @Transactional(readOnly = true)
    fun findAll(): List<ContractPricingPolicyEntity> =
        ContractPricingPolicyEntity.all()
            .orderBy(ContractPricingPolicyTable.effectiveFrom to SortOrder.DESC)
            .toList()

    /** 판을 지우기 전에 행을 잠근다. */
    @Transactional(propagation = Propagation.MANDATORY)
    fun findByIdForUpdate(id: UUID): ContractPricingPolicyEntity? =
        ContractPricingPolicyEntity.find { ContractPricingPolicyTable.id eq id }.forUpdate().firstOrNull()

    @Transactional(readOnly = true)
    fun existsByEffectiveFrom(date: LocalDate): Boolean =
        ContractPricingPolicyTable.selectAll().where { ContractPricingPolicyTable.effectiveFrom eq date }.limit(1).any()

    /** 여러 판의 납부 방식별 보너스를 한 번에 조회한다. */
    @Transactional(readOnly = true)
    fun findPlanRules(policyIds: Collection<UUID>): List<ContractPricingPlanRuleEntity> =
        if (policyIds.isEmpty()) {
            emptyList()
        } else {
            ContractPricingPlanRuleEntity.find { ContractPricingPlanRuleTable.policyId inList policyIds.map(::policyRef) }.toList()
        }

    /** 여러 판의 할인 구간을 최소 유상 정류장 수 오름차순으로 한 번에 조회한다. */
    @Transactional(readOnly = true)
    fun findDiscountTiers(policyIds: Collection<UUID>): List<ContractPricingDiscountTierEntity> =
        if (policyIds.isEmpty()) {
            emptyList()
        } else {
            ContractPricingDiscountTierEntity.find { ContractPricingDiscountTierTable.policyId inList policyIds.map(::policyRef) }
                .orderBy(ContractPricingDiscountTierTable.minPaidStops to SortOrder.ASC)
                .toList()
        }

    /** 판과 그 판의 보너스·할인 구간을 지운다. */
    @Transactional(propagation = Propagation.MANDATORY)
    fun delete(policyId: UUID) {
        val ref = policyRef(policyId)
        ContractPricingDiscountTierTable.deleteWhere { ContractPricingDiscountTierTable.policyId eq ref }
        ContractPricingPlanRuleTable.deleteWhere { ContractPricingPlanRuleTable.policyId eq ref }
        ContractPricingPolicyTable.deleteWhere { ContractPricingPolicyTable.id eq policyId }
    }

    private fun policyRef(id: UUID) = EntityID(id, ContractPricingPolicyTable)
}
