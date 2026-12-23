package com.media.bus.iam.sales.repository

import com.media.bus.iam.sales.entity.SalesAgencyEntity
import com.media.bus.iam.sales.entity.SalesAgencyTable
import com.media.bus.iam.sales.entity.enums.SalesAgencyStatus
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.inList
import org.jetbrains.exposed.v1.core.neq
import org.springframework.stereotype.Repository
import java.util.*

/** 대행사 Repository */
@Repository
class SalesAgencyRepository {

    fun findById(id: UUID): SalesAgencyEntity? = SalesAgencyEntity.findById(id)

    /** 대행사 행을 잠그고 읽는다 */
    fun findByIdForUpdate(id: UUID): SalesAgencyEntity? =
        SalesAgencyEntity.find { SalesAgencyTable.id eq id }.forUpdate().firstOrNull()

    /** 거래 상태로 거르고 이름순으로 돌려준다. 상태가 없으면 전체 */
    fun findAll(status: SalesAgencyStatus?): List<SalesAgencyEntity> {
        val query = if (status == null) SalesAgencyEntity.all() else SalesAgencyEntity.find { SalesAgencyTable.status eq status }

        return query.orderBy(SalesAgencyTable.name to SortOrder.ASC).toList()
    }

    /** 대행사들을 한 번에 읽는다. 없는 것은 빠진다 */
    fun findAllByIds(ids: Collection<UUID>): List<SalesAgencyEntity> = SalesAgencyEntity.find { SalesAgencyTable.id inList ids }.toList()

    /** 다른 대행사가 같은 이름을 쓰는지 확인한다 */
    fun existsByName(name: String, excludeId: UUID? = null): Boolean =
        SalesAgencyEntity.find {
            if (excludeId == null) SalesAgencyTable.name eq name else (SalesAgencyTable.name eq name) and (SalesAgencyTable.id neq excludeId)
        }.limit(1).any()
}
