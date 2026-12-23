package com.media.bus.stop.grade.entity

import com.media.bus.common.entity.common.BaseEntity
import com.media.bus.common.entity.common.UuidV7
import com.media.bus.stop.grade.entity.enums.SalesGrade
import org.jetbrains.exposed.v1.core.dao.id.EntityID
import org.jetbrains.exposed.v1.dao.java.UUIDEntityClass
import java.math.BigDecimal
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneId
import java.util.*

/** 등급별 월 단가 Exposed DAO 엔티티. 만든 뒤 바꾸지 않는다 */
class GradePriceEntity(
    id: EntityID<UUID>,
) : BaseEntity(id) {

    companion object : UUIDEntityClass<GradePriceEntity>(GradePriceTable) {

        /** 등급별 단가를 만든다. 시작일과 금액은 서비스가 먼저 확인한다 */
        fun create(
            grade: SalesGrade,
            effectiveFrom: LocalDate,
            monthlyPrice: BigDecimal,
            createdBy: UUID,
        ): GradePriceEntity =
            new(UuidV7.generate()) {
                this.grade = grade
                this.effectiveFrom = effectiveFrom
                this.monthlyPrice = monthlyPrice
                this.createdBy = createdBy
                this.createdAt = OffsetDateTime.now(ZoneId.of("Asia/Seoul"))
            }
    }

    var grade by GradePriceTable.grade
        private set
    var effectiveFrom by GradePriceTable.effectiveFrom
        private set
    var monthlyPrice by GradePriceTable.monthlyPrice
        private set
    var createdBy by GradePriceTable.createdBy
        private set
    var createdAt by GradePriceTable.createdAt
        private set
}
