package com.media.bus.iam.sales.entity

import com.media.bus.common.entity.common.BaseEntity
import com.media.bus.common.entity.common.UuidV7
import org.jetbrains.exposed.v1.core.dao.id.EntityID
import org.jetbrains.exposed.v1.dao.java.UUIDEntityClass
import java.math.BigDecimal
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneId
import java.util.*

/** 대행사별 고정 수수료율 판 Exposed DAO 엔티티. 만든 뒤 바꾸지 않는다 */
class SalesAgencyRateEntity(
    id: EntityID<UUID>,
) : BaseEntity(id) {

    companion object : UUIDEntityClass<SalesAgencyRateEntity>(SalesAgencyRateTable) {

        /** 대행사 요율 판을 만든다. 등록 순번은 서비스가 대행사 행을 잠근 뒤 정한다 */
        fun create(
            agency: SalesAgencyEntity,
            rate: BigDecimal,
            effectiveFrom: LocalDate,
            revision: Int,
            reason: String?,
            createdBy: UUID,
        ): SalesAgencyRateEntity = new(UuidV7.generate()) {
            this.agencyId = agency.id
            this.rate = rate
            this.effectiveFrom = effectiveFrom
            this.revision = revision
            this.reason = reason
            this.createdBy = createdBy
            this.createdAt = OffsetDateTime.now(ZoneId.of("Asia/Seoul"))
        }
    }

    var agencyId by SalesAgencyRateTable.agencyId
        private set
    var rate by SalesAgencyRateTable.rate
        private set
    var effectiveFrom by SalesAgencyRateTable.effectiveFrom
        private set
    var revision by SalesAgencyRateTable.revision
        private set
    var reason by SalesAgencyRateTable.reason
        private set
    var createdBy by SalesAgencyRateTable.createdBy
        private set
    var createdAt by SalesAgencyRateTable.createdAt
        private set
}
