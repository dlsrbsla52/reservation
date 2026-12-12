package com.media.bus.iam.sales.repository

import com.media.bus.iam.member.entity.MemberTable
import com.media.bus.iam.sales.dto.SellerTypeFilter
import com.media.bus.iam.sales.entity.SellerTypePeriodEntity
import com.media.bus.iam.sales.entity.SellerTypePeriodTable
import org.jetbrains.exposed.v1.core.Op
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.greaterEq
import org.jetbrains.exposed.v1.core.inList
import org.jetbrains.exposed.v1.core.inSubQuery
import org.jetbrains.exposed.v1.core.isNull
import org.jetbrains.exposed.v1.core.lessEq
import org.jetbrains.exposed.v1.core.notInSubQuery
import org.jetbrains.exposed.v1.core.or
import org.jetbrains.exposed.v1.jdbc.select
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

    /** 회원별 기간을 시작일 오름차순으로 한 번에 돌려준다. 기간이 없는 회원은 빠진다 */
    fun findAllByMemberIds(memberIds: Collection<UUID>): Map<UUID, List<SellerTypePeriodEntity>> {
        if (memberIds.isEmpty()) return emptyMap()

        return SellerTypePeriodEntity.find { SellerTypePeriodTable.memberId inList memberIds }
            .orderBy(SellerTypePeriodTable.effectiveFrom to SortOrder.ASC)
            .groupBy { it.memberId }
    }

    /** 기준일이 기간 안에 드는 회원별 기간을 돌려준다 */
    fun findCoveringDate(memberIds: Collection<UUID>, date: LocalDate): List<SellerTypePeriodEntity> {
        if (memberIds.isEmpty()) return emptyList()

        return SellerTypePeriodEntity.find { (SellerTypePeriodTable.memberId inList memberIds) and covering(date) }
            .orderBy(SellerTypePeriodTable.effectiveFrom to SortOrder.ASC)
            .toList()
    }

    /** 회원 조회에 붙이는 조건. 기준일에 그 유형의 기간이 있는 회원, NONE이면 기준일에 기간이 없는 회원이다 */
    fun memberTypeOn(date: LocalDate, filter: SellerTypeFilter): Op<Boolean> {
        val sellerType = filter.sellerType
        val periods = SellerTypePeriodTable.select(SellerTypePeriodTable.memberId).where {
            if (sellerType == null) covering(date) else covering(date) and (SellerTypePeriodTable.sellerType eq sellerType)
        }

        return if (sellerType == null) MemberTable.id notInSubQuery periods else MemberTable.id inSubQuery periods
    }

    private fun covering(date: LocalDate): Op<Boolean> =
        (SellerTypePeriodTable.effectiveFrom lessEq date) and
            (SellerTypePeriodTable.effectiveTo.isNull() or (SellerTypePeriodTable.effectiveTo greaterEq date))
}
