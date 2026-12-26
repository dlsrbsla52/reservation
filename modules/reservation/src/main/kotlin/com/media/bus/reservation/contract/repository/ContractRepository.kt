package com.media.bus.reservation.contract.repository

import com.media.bus.common.persistence.containsPattern
import com.media.bus.reservation.contract.dto.request.AdminContractSearchCondition
import com.media.bus.reservation.contract.entity.ContractEntity
import com.media.bus.reservation.contract.entity.ContractTable
import com.media.bus.reservation.contract.entity.enums.ContractStatus
import org.jetbrains.exposed.v1.core.*
import org.jetbrains.exposed.v1.jdbc.select
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.springframework.stereotype.Repository
import org.springframework.transaction.annotation.Propagation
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
            .orderBy(ContractTable.createdAt to SortOrder.DESC, ContractTable.id to SortOrder.DESC)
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
            conditions += ContractTable.contractName like containsPattern(it)
        }
        condition.contractStartFrom?.let { conditions += ContractTable.contractStartDate greaterEq it }
        condition.contractStartTo?.let { conditions += ContractTable.contractStartDate lessEq it }

        return conditions.reduceOrNull { acc, op -> acc and op } ?: Op.TRUE
    }

    @Transactional(readOnly = true)
    fun findById(id: UUID): ContractEntity? = ContractEntity.findById(id)

    /** 상태나 납부를 바꾸기 전에 계약 행을 잠근다. */
    @Transactional(propagation = Propagation.MANDATORY)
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
            .where { (ContractTable.stopId eq stopId) and (ContractTable.slotNo eq slotNo) and occupyingDuring(start, end) }
            .limit(1)
            .any()

    /** 정류장들에서 `[start, end)` 기간과 겹치는 점유 계약(PENDING/ACTIVE)을 모두 시작 일시 순으로 조회한다. */
    @Transactional(readOnly = true)
    fun findOccupyingOverlaps(
        stopIds: Collection<UUID>,
        start: OffsetDateTime,
        end: OffsetDateTime,
    ): List<ContractEntity> =
        ContractEntity.find { (ContractTable.stopId inList stopIds) and occupyingDuring(start, end) }
            .orderBy(ContractTable.contractStartDate to SortOrder.ASC, ContractTable.id to SortOrder.ASC)
            .toList()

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
                    occupying() and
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
            .where { (ContractTable.stopId inList stopIds) and (ContractTable.slotNo eq slotNo) and occupyingDuring(start, end) }
            .withDistinct()
            .map { it[ContractTable.stopId] }
            .toSet()

    /** 종료 일시가 [now]보다 뒤인 점유 계약의 정류장. 아직 시작하지 않은 계약도 넣는다 */
    @Transactional(readOnly = true)
    fun findStopIdsOccupiedNowOrLater(now: OffsetDateTime): Set<UUID> =
        ContractTable.select(ContractTable.stopId)
            .where { occupyingNowOrLater(now, null) }
            .withDistinct()
            .map { it[ContractTable.stopId] }
            .toSet()

    /** 종료 일시가 [now]보다 뒤인 점유 계약을 최신 생성순으로 [limit]건까지. [stopIds]가 있으면 그 정류장만 찾는다 */
    @Transactional(readOnly = true)
    fun findOccupyingNowOrLater(
        now: OffsetDateTime,
        stopIds: Collection<UUID>?,
        limit: Int,
    ): List<ContractEntity> =
        ContractEntity.find { occupyingNowOrLater(now, stopIds) }
            .orderBy(ContractTable.createdAt to SortOrder.DESC, ContractTable.id to SortOrder.DESC)
            .limit(limit)
            .toList()

    /** [findOccupyingNowOrLater]와 같은 조건의 전체 건수 */
    @Transactional(readOnly = true)
    fun countOccupyingNowOrLater(now: OffsetDateTime, stopIds: Collection<UUID>?): Long =
        ContractTable.selectAll().where { occupyingNowOrLater(now, stopIds) }.count()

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
            .orderBy(ContractTable.createdAt to SortOrder.DESC, ContractTable.id to SortOrder.DESC)
            .limit(size)
            .offset(start = page.toLong() * size)
            .toList()

    /** 광고면을 차지하는 계약. DB 제외 제약 `ex_contract_slot_period`의 상태 조건과 같다 */
    private fun occupying(): Op<Boolean> = ContractTable.status inList ContractStatus.OCCUPYING

    private fun occupyingNowOrLater(now: OffsetDateTime, stopIds: Collection<UUID>?): Op<Boolean> =
        listOfNotNull(occupying(), ContractTable.contractEndDate greater now, stopIds?.let { ContractTable.stopId inList it })
            .reduce { acc, op -> acc and op }

    /** `[start, end)`와 겹치는 점유 계약. 맞닿은 기간은 겹치지 않는다 */
    private fun occupyingDuring(start: OffsetDateTime, end: OffsetDateTime): Op<Boolean> =
        occupying() and (ContractTable.contractStartDate less end) and (ContractTable.contractEndDate greater start)
}
