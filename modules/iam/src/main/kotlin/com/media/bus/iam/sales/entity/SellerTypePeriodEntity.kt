package com.media.bus.iam.sales.entity

import com.media.bus.common.entity.common.BaseEntity
import com.media.bus.common.entity.common.UuidV7
import com.media.bus.iam.sales.entity.enums.SellerType
import org.jetbrains.exposed.v1.core.dao.id.EntityID
import org.jetbrains.exposed.v1.dao.java.UUIDEntityClass
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneId
import java.util.*

/** 직원 판매자 유형 적용 기간 Exposed DAO 엔티티 */
class SellerTypePeriodEntity(
    id: EntityID<UUID>,
) : BaseEntity(id) {

    companion object : UUIDEntityClass<SellerTypePeriodEntity>(SellerTypePeriodTable) {

        /** 판매자 유형 기간을 만든다. 겹침 검사는 서비스가 회원 행을 잠근 뒤 한다 */
        fun create(
            memberId: UUID,
            sellerType: SellerType,
            effectiveFrom: LocalDate,
            effectiveTo: LocalDate?,
            closedPeriodId: UUID?,
            reason: String?,
            createdBy: UUID,
        ): SellerTypePeriodEntity = new(UuidV7.generate()) {
            this.memberId = memberId
            this.sellerType = sellerType
            this.effectiveFrom = effectiveFrom
            this.effectiveTo = effectiveTo
            this.closedPeriodId = closedPeriodId
            this.reason = reason
            this.createdBy = createdBy
            this.createdAt = OffsetDateTime.now(ZoneId.of("Asia/Seoul"))
        }
    }

    var memberId by SellerTypePeriodTable.memberId
        private set
    var sellerType by SellerTypePeriodTable.sellerType
        private set
    var effectiveFrom by SellerTypePeriodTable.effectiveFrom
        private set
    var effectiveTo by SellerTypePeriodTable.effectiveTo
        private set
    var closedPeriodId by SellerTypePeriodTable.closedPeriodId
        private set
    var reason by SellerTypePeriodTable.reason
        private set
    var createdBy by SellerTypePeriodTable.createdBy
        private set
    var createdAt by SellerTypePeriodTable.createdAt
        private set

    /** 다음 기간이 시작하기 전날로 끝낸다 */
    fun closeBefore(nextStart: LocalDate) {
        effectiveTo = nextStart.minusDays(1)
    }

    /** 자동으로 채운 종료일을 비워 다시 끝나지 않은 기간으로 만든다 */
    fun reopen() {
        effectiveTo = null
    }
}
