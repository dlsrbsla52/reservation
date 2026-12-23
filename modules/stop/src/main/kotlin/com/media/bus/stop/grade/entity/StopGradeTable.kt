package com.media.bus.stop.grade.entity

import com.media.bus.common.entity.common.BaseTable
import org.jetbrains.exposed.v1.core.java.javaUUID

/** 등급표의 한 줄. 잘못된 값도 보고서에 보여 주려고 글자 그대로 저장한다 */
object StopGradeTable : BaseTable("stop.stop_grade") {

    val gradeTableId = javaUUID("grade_table_id")
    val lineNo = integer("line_no")
    val standardStopId = varchar("standard_stop_id", 50).nullable()
    val arsNo = varchar("ars_no", 50).nullable()
    val stopName = varchar("stop_name", 100).nullable()
    val grade = varchar("grade", 20).nullable()
    val managedStopId = javaUUID("managed_stop_id").nullable()

    init {
        uniqueIndex("uq_stop_grade_table_line", gradeTableId, lineNo)
    }
}
