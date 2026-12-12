package com.media.bus.iam.sales.repository

import com.media.bus.iam.sales.entity.CommissionRateTableEntity
import com.media.bus.iam.sales.entity.CommissionRateTableTable
import com.media.bus.iam.sales.entity.enums.SellerType
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.lessEq
import org.jetbrains.exposed.v1.core.max
import org.jetbrains.exposed.v1.jdbc.select
import org.springframework.stereotype.Repository
import java.time.LocalDate

/** 수수료 요율표 판 Repository */
@Repository
class CommissionRateTableRepository {

    /** 유형의 판을 최신 적용 순(시작일, 등록 순번 내림차순)으로 돌려준다. 유형이 없으면 전체 */
    fun findAll(sellerType: SellerType?): List<CommissionRateTableEntity> {
        val query = if (sellerType == null) {
            CommissionRateTableEntity.all()
        } else {
            CommissionRateTableEntity.find { CommissionRateTableTable.sellerType eq sellerType }
        }

        return query.orderBy(*LATEST_FIRST).toList()
    }

    /** 기준일에 적용되는 유형의 판. 시작일이 기준일 이하인 것 중 가장 늦고, 같으면 등록 순번이 큰 판이다 */
    fun findEffective(sellerType: SellerType, date: LocalDate): CommissionRateTableEntity? =
        CommissionRateTableEntity.find {
            (CommissionRateTableTable.sellerType eq sellerType) and (CommissionRateTableTable.effectiveFrom lessEq date)
        }.orderBy(*LATEST_FIRST).limit(1).firstOrNull()

    /** 유형의 요율표 등록을 트랜잭션이 끝날 때까지 직렬화한다 */
    fun lockSellerType(sellerType: SellerType) = lockUntilCommit("auth.commission_rate_table:${sellerType.name}")

    /** 유형·시작일의 다음 등록 순번. 유형을 잠근 뒤 부른다 */
    fun nextRevision(sellerType: SellerType, effectiveFrom: LocalDate): Int {
        val max = CommissionRateTableTable.revision.max()

        return (
            CommissionRateTableTable.select(max)
                .where { (CommissionRateTableTable.sellerType eq sellerType) and (CommissionRateTableTable.effectiveFrom eq effectiveFrom) }
                .firstOrNull()?.get(max) ?: 0
            ) + 1
    }

    private companion object {

        val LATEST_FIRST = arrayOf(
            CommissionRateTableTable.effectiveFrom to SortOrder.DESC,
            CommissionRateTableTable.revision to SortOrder.DESC,
        )
    }
}
