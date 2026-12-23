package com.media.bus.stop.grade.entity

import com.media.bus.common.entity.common.BaseTable
import com.media.bus.stop.grade.entity.enums.SalesGrade
import org.jetbrains.exposed.v1.core.java.javaUUID
import org.jetbrains.exposed.v1.javatime.date
import org.jetbrains.exposed.v1.javatime.timestampWithTimeZone
import java.time.OffsetDateTime
import java.time.ZoneId

/** 등급별 월 단가 테이블. 고치지 않고 쌓으며 등급과 적용 시작일이 유니크다 */
object GradePriceTable : BaseTable("stop.grade_price") {

    val grade = enumerationByName<SalesGrade>("grade", 20)
    val effectiveFrom = date("effective_from")
    val monthlyPrice = decimal("monthly_price", 15, 2)
    val createdBy = javaUUID("created_by")
    val createdAt = timestampWithTimeZone("created_at")
        .also { it.defaultValueFun = { OffsetDateTime.now(ZoneId.of("Asia/Seoul")) } }

    init {
        uniqueIndex("uq_grade_price_grade_effective_from", grade, effectiveFrom)
    }
}
