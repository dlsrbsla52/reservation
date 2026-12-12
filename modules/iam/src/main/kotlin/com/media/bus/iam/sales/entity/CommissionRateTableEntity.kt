package com.media.bus.iam.sales.entity

import com.media.bus.common.entity.common.BaseEntity
import com.media.bus.common.entity.common.UuidV7
import com.media.bus.iam.sales.entity.enums.SellerType
import org.jetbrains.exposed.v1.core.dao.id.EntityID
import org.jetbrains.exposed.v1.dao.java.UUIDEntityClass
import java.math.BigDecimal
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneId
import java.util.*

/** 판매자 유형별 수수료 요율표 판 Exposed DAO 엔티티. 만든 뒤 바꾸지 않는다 */
class CommissionRateTableEntity(
    id: EntityID<UUID>,
) : BaseEntity(id) {

    companion object : UUIDEntityClass<CommissionRateTableEntity>(CommissionRateTableTable) {

        /** 요율표 판을 만든다. 유형별 필수 칸 검사와 등록 순번은 서비스가 유형을 잠근 뒤 정한다 */
        fun create(
            sellerType: SellerType,
            effectiveFrom: LocalDate,
            revision: Int,
            baseRate: BigDecimal,
            premiumRate: BigDecimal,
            lowTierCount: Int?,
            lowTierRate: BigDecimal?,
            premiumCountsTowardTier: Boolean?,
            reason: String?,
            createdBy: UUID,
        ): CommissionRateTableEntity = new(UuidV7.generate()) {
            this.sellerType = sellerType
            this.effectiveFrom = effectiveFrom
            this.revision = revision
            this.baseRate = baseRate
            this.premiumRate = premiumRate
            this.lowTierCount = lowTierCount
            this.lowTierRate = lowTierRate
            this.premiumCountsTowardTier = premiumCountsTowardTier
            this.reason = reason
            this.createdBy = createdBy
            this.createdAt = OffsetDateTime.now(ZoneId.of("Asia/Seoul"))
        }
    }

    var sellerType by CommissionRateTableTable.sellerType
        private set
    var effectiveFrom by CommissionRateTableTable.effectiveFrom
        private set
    var revision by CommissionRateTableTable.revision
        private set
    var baseRate by CommissionRateTableTable.baseRate
        private set
    var premiumRate by CommissionRateTableTable.premiumRate
        private set
    var lowTierCount by CommissionRateTableTable.lowTierCount
        private set
    var lowTierRate by CommissionRateTableTable.lowTierRate
        private set
    var premiumCountsTowardTier by CommissionRateTableTable.premiumCountsTowardTier
        private set
    var reason by CommissionRateTableTable.reason
        private set
    var createdBy by CommissionRateTableTable.createdBy
        private set
    var createdAt by CommissionRateTableTable.createdAt
        private set
}
