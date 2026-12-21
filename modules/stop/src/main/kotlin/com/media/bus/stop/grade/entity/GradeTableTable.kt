package com.media.bus.stop.grade.entity

import com.media.bus.common.entity.common.DateBaseTable
import com.media.bus.stop.grade.entity.enums.GradeTableStatus
import org.jetbrains.exposed.v1.core.java.javaUUID
import org.jetbrains.exposed.v1.javatime.date
import org.jetbrains.exposed.v1.javatime.timestampWithTimeZone

/** 등급표 테이블. CURRENT가 하나뿐이라는 제약은 changelog에 있다 */
object GradeTableTable : DateBaseTable("stop.grade_table") {

    val baseDate = date("base_date")
    val status = enumerationByName<GradeTableStatus>("status", 20)
    val declaredCount = integer("declared_count")
    val memo = varchar("memo", 200).nullable()
    val createdBy = javaUUID("created_by")
    val activatedBy = javaUUID("activated_by").nullable()
    val activatedAt = timestampWithTimeZone("activated_at").nullable()
}
