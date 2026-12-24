package com.media.bus.stop.grade.repository

import com.media.bus.stop.grade.entity.GradePriceEntity
import com.media.bus.stop.grade.entity.GradePriceTable
import com.media.bus.stop.grade.entity.enums.SalesGrade
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.inList
import org.jetbrains.exposed.v1.core.lessEq
import org.springframework.stereotype.Repository
import java.math.BigDecimal
import java.time.LocalDate
import java.util.*

/** 등급별 단가 저장소 */
@Repository
class GradePriceRepository {

    /** 모든 단가를 등급 순서, 최신 시작일 순으로 돌려준다 */
    fun findAll(): List<GradePriceEntity> =
        GradePriceEntity.all()
            .orderBy(GradePriceTable.effectiveFrom to SortOrder.DESC)
            .sortedBy { it.grade.ordinal }

    /** 단가 줄을 잠그고 돌려준다. 없으면 null이다 */
    fun findForUpdate(id: UUID): GradePriceEntity? = GradePriceEntity.find { GradePriceTable.id eq id }.forUpdate().firstOrNull()

    /** 기준일에 등급마다 적용되는 단가. 그런 단가가 없는 등급은 맵에 없다 */
    fun findPricesOn(grades: Collection<SalesGrade>, baseDate: LocalDate): Map<SalesGrade, BigDecimal> {
        if (grades.isEmpty()) return emptyMap()

        return GradePriceEntity
            .find { (GradePriceTable.grade inList grades.distinct()) and (GradePriceTable.effectiveFrom lessEq baseDate) }
            .effectiveOn(baseDate)
            .mapValues { (_, price) -> price.monthlyPrice }
    }
}

/** 등급마다 기준일에 적용되는 단가(시작일이 기준일 이하인 것 가운데 가장 늦은 것)를 고른다 */
internal fun Iterable<GradePriceEntity>.effectiveOn(baseDate: LocalDate): Map<SalesGrade, GradePriceEntity> =
    filter { it.effectiveFrom <= baseDate }
        .groupBy { it.grade }
        .mapValues { (_, started) -> started.maxBy { it.effectiveFrom } }
