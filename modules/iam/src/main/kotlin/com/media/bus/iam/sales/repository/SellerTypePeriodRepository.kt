package com.media.bus.iam.sales.repository

import com.media.bus.iam.sales.entity.SellerTypePeriodEntity
import com.media.bus.iam.sales.entity.SellerTypePeriodTable
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.greaterEq
import org.jetbrains.exposed.v1.core.inList
import org.jetbrains.exposed.v1.core.isNull
import org.jetbrains.exposed.v1.core.lessEq
import org.jetbrains.exposed.v1.core.or
import org.springframework.stereotype.Repository
import java.time.LocalDate
import java.util.*

/** 판매자 유형 기간 Repository */
@Repository
class SellerTypePeriodRepository {

    /** 회원의 기간을 시작일 오름차순으로 돌려준다 */
    fun findAllByMemberId(memberId: UUID): List<SellerTypePeriodEntity> =
        SellerTypePeriodEntity.find { SellerTypePeriodTable.memberId eq memberId }
            .orderBy(SellerTypePeriodTable.effectiveFrom to SortOrder.ASC)
            .toList()

    /** 기준일이 기간 안에 드는 회원별 기간을 돌려준다 */
    fun findCoveringDate(memberIds: Collection<UUID>, date: LocalDate): List<SellerTypePeriodEntity> {
        if (memberIds.isEmpty()) return emptyList()
        return SellerTypePeriodEntity.find {
            (SellerTypePeriodTable.memberId inList memberIds) and
                (SellerTypePeriodTable.effectiveFrom lessEq date) and
                (SellerTypePeriodTable.effectiveTo.isNull() or (SellerTypePeriodTable.effectiveTo greaterEq date))
        }.orderBy(SellerTypePeriodTable.effectiveFrom to SortOrder.ASC).toList()
    }
}
