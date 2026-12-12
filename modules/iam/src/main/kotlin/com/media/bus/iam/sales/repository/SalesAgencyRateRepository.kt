package com.media.bus.iam.sales.repository

import com.media.bus.iam.sales.entity.SalesAgencyRateEntity
import com.media.bus.iam.sales.entity.SalesAgencyRateTable
import com.media.bus.iam.sales.entity.SalesAgencyTable
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.dao.id.EntityID
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.inList
import org.jetbrains.exposed.v1.core.lessEq
import org.jetbrains.exposed.v1.core.max
import org.jetbrains.exposed.v1.jdbc.select
import org.springframework.stereotype.Repository
import java.time.LocalDate
import java.util.*

/** 대행사 요율 판 Repository */
@Repository
class SalesAgencyRateRepository {

    /** 대행사의 판을 최신 적용 순(시작일, 등록 순번 내림차순)으로 돌려준다 */
    fun findAllByAgencyId(agencyId: UUID): List<SalesAgencyRateEntity> =
        SalesAgencyRateEntity.find { SalesAgencyRateTable.agencyId eq EntityID(agencyId, SalesAgencyTable) }
            .orderBy(*LATEST_FIRST)
            .toList()

    /** 기준일에 적용되는 대행사별 판. 시작일이 기준일 이하인 것 중 가장 늦고, 같으면 등록 순번이 큰 판이다 */
    fun findEffective(agencyIds: Collection<UUID>, date: LocalDate): Map<UUID, SalesAgencyRateEntity> {
        if (agencyIds.isEmpty()) return emptyMap()

        return SalesAgencyRateEntity.find {
            (SalesAgencyRateTable.agencyId inList agencyIds.map { EntityID(it, SalesAgencyTable) }) and
                (SalesAgencyRateTable.effectiveFrom lessEq date)
        }.orderBy(*LATEST_FIRST)
            .groupBy { it.agencyId.value }
            .mapValues { (_, versions) -> versions.first() }
    }

    /** 대행사·시작일의 다음 등록 순번. 대행사 행을 잠근 뒤 부른다 */
    fun nextRevision(agencyId: UUID, effectiveFrom: LocalDate): Int {
        val max = SalesAgencyRateTable.revision.max()

        return (
            SalesAgencyRateTable.select(max)
                .where {
                    (SalesAgencyRateTable.agencyId eq EntityID(agencyId, SalesAgencyTable)) and
                        (SalesAgencyRateTable.effectiveFrom eq effectiveFrom)
                }
                .firstOrNull()?.get(max) ?: 0
            ) + 1
    }

    private companion object {

        val LATEST_FIRST = arrayOf(
            SalesAgencyRateTable.effectiveFrom to SortOrder.DESC,
            SalesAgencyRateTable.revision to SortOrder.DESC,
        )
    }
}
