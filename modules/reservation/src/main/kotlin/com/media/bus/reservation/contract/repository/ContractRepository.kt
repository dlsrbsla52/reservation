package com.media.bus.reservation.contract.repository

import com.media.bus.reservation.contract.dto.request.AdminContractSearchCondition
import com.media.bus.reservation.contract.entity.ContractEntity
import com.media.bus.reservation.contract.entity.ContractTable
import com.media.bus.reservation.contract.entity.enums.ContractStatus
import org.jetbrains.exposed.v1.core.*
import org.jetbrains.exposed.v1.jdbc.select
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.springframework.stereotype.Repository
import org.springframework.transaction.annotation.Transactional
import java.time.OffsetDateTime
import java.util.*

/** 계약 저장소 */
@Repository
class ContractRepository {

    /** 관리자 검색 조건에 맞는 계약을 비회원 계약까지 포함해 최신 생성순으로 조회한다. */
    @Transactional(readOnly = true)
    fun searchAdminContracts(
        condition: AdminContractSearchCondition,
        page: Int,
        size: Int,
    ): List<ContractEntity> {
        val predicate = adminSearchPredicate(condition)

        return ContractTable.selectAll()
            .where { predicate }
            .orderBy(ContractTable.createdAt to SortOrder.DESC)
            .limit(size)
            .offset(start = page.toLong() * size)
            .map { ContractEntity.wrapRow(it) }
    }

    /** 목록 쿼리와 완전히 동일한 조건으로 전체 건수를 계산한다. */
    @Transactional(readOnly = true)
    fun countAdminContracts(condition: AdminContractSearchCondition): Long =
        ContractTable.selectAll().where { adminSearchPredicate(condition) }.count()

    private fun adminSearchPredicate(condition: AdminContractSearchCondition): Op<Boolean> {
        val conditions = mutableListOf<Op<Boolean>>()
        condition.memberId?.let { conditions += ContractTable.memberId eq it }
        condition.stopId?.let { conditions += ContractTable.stopId eq it }
        condition.status?.let { conditions += ContractTable.status eq it }
        condition.keyword?.trim()?.takeIf { it.isNotEmpty() }?.let {
            val pattern = LikePattern("%", '\\') + LikePattern.ofLiteral(it) + LikePattern("%", '\\')
            conditions += ContractTable.contractName like pattern
        }
        condition.contractStartFrom?.let { conditions += ContractTable.contractStartDate greaterEq it }
        condition.contractStartTo?.let { conditions += ContractTable.contractStartDate lessEq it }

        return conditions.reduceOrNull { acc, op -> acc and op } ?: Op.TRUE
    }

    @Transactional(readOnly = true)
    fun findById(id: UUID): ContractEntity? = ContractEntity.findById(id)

    @Transactional
    fun findByIdForUpdate(id: UUID): ContractEntity? =
        ContractEntity.find { ContractTable.id eq id }.forUpdate().firstOrNull()

    /** 광고면에 `[start, end)` 기간과 겹치는 점유 계약(PENDING/ACTIVE)이 있는지 확인한다. */
    @Transactional(readOnly = true)
    fun existsOccupyingOverlap(
        stopId: UUID,
        slotNo: Short,
        start: OffsetDateTime,
        end: OffsetDateTime,
    ): Boolean =
        ContractTable.selectAll()
            .where {
                (ContractTable.stopId eq stopId) and
                    (ContractTable.slotNo eq slotNo) and
                    (ContractTable.status inList ContractStatus.OCCUPYING) and
                    (ContractTable.contractStartDate less end) and
                    (ContractTable.contractEndDate greater start)
            }
            .limit(1)
            .any()

    /** 정류장들에서 `[start, end)` 기간과 겹치는 점유 계약(PENDING/ACTIVE)을 모두 시작 일시 순으로 조회한다. */
    @Transactional(readOnly = true)
    fun findOccupyingOverlaps(
        stopIds: Collection<UUID>,
        start: OffsetDateTime,
        end: OffsetDateTime,
    ): List<ContractEntity> =
        ContractEntity.find {
            (ContractTable.stopId inList stopIds) and
                (ContractTable.status inList ContractStatus.OCCUPYING) and
                (ContractTable.contractStartDate less end) and
                (ContractTable.contractEndDate greater start)
        }
            .orderBy(ContractTable.contractStartDate to SortOrder.ASC, ContractTable.id to SortOrder.ASC)
            .toList()

    /** 특정 시점에 광고면을 점유 중인 계약이 있는지 확인한다. */
    @Transactional(readOnly = true)
    fun existsOccupyingAt(
        stopId: UUID,
        slotNo: Short,
        at: OffsetDateTime,
    ): Boolean =
        ContractTable.selectAll()
            .where {
                (ContractTable.stopId eq stopId) and
                    (ContractTable.slotNo eq slotNo) and
                    (ContractTable.status inList ContractStatus.OCCUPYING) and
                    (ContractTable.contractStartDate lessEq at) and
                    (ContractTable.contractEndDate greater at)
            }
            .limit(1)
            .any()

    /** 종료 일시가 [after]보다 뒤인 점유 계약(PENDING/ACTIVE)이 있는 정류장. 아직 시작하지 않은 계약도 넣는다. */
    @Transactional(readOnly = true)
    fun findStopIdsOccupiedAfter(
        stopIds: Collection<UUID>,
        slotNo: Short,
        after: OffsetDateTime,
    ): Set<UUID> =
        ContractTable.select(ContractTable.stopId)
            .where {
                (ContractTable.stopId inList stopIds) and
                    (ContractTable.slotNo eq slotNo) and
                    (ContractTable.status inList ContractStatus.OCCUPYING) and
                    (ContractTable.contractEndDate greater after)
            }
            .withDistinct()
            .map { it[ContractTable.stopId] }
            .toSet()

    /** `[start, end)`와 겹치는 점유 계약(PENDING/ACTIVE)이 있는 정류장. 아직 시작하지 않은 계약도 넣는다. */
    @Transactional(readOnly = true)
    fun findStopIdsOccupiedDuring(
        stopIds: Collection<UUID>,
        slotNo: Short,
        start: OffsetDateTime,
        end: OffsetDateTime,
    ): Set<UUID> =
        ContractTable.select(ContractTable.stopId)
            .where {
                (ContractTable.stopId inList stopIds) and
                    (ContractTable.slotNo eq slotNo) and
                    (ContractTable.status inList ContractStatus.OCCUPYING) and
                    (ContractTable.contractStartDate less end) and
                    (ContractTable.contractEndDate greater start)
            }
            .withDistinct()
            .map { it[ContractTable.stopId] }
            .toSet()

    /** 본인 소유 계약만 조회. 다른 회원 계약이면 null 을 반환하여 인가 검증에 사용한다. */
    @Transactional(readOnly = true)
    fun findByIdAndMemberId(id: UUID, memberId: UUID): ContractEntity? =
        ContractEntity.find {
            (ContractTable.id eq id) and (ContractTable.memberId eq memberId)
        }.firstOrNull()

    /** 회원 계약 총 건수. 페이지네이션 메타에 사용한다. */
    @Transactional(readOnly = true)
    fun countByMemberId(memberId: UUID): Long =
        ContractTable.selectAll().where { ContractTable.memberId eq memberId }.count()

    /** 회원의 계약 목록을 생성일 내림차순으로 페이지 조회한다. */
    @Transactional(readOnly = true)
    fun findByMemberIdPaged(
        memberId: UUID,
        page: Int,
        size: Int,
    ): List<ContractEntity> =
        ContractEntity.find { ContractTable.memberId eq memberId }
            .orderBy(ContractTable.createdAt to SortOrder.DESC)
            .limit(size)
            .offset(start = page.toLong() * size)
            .toList()
}
