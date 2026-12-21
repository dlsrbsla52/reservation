package com.media.bus.stop.grade.repository

import com.media.bus.stop.entity.StopTable
import com.media.bus.stop.grade.entity.GradeTableTable
import com.media.bus.stop.grade.entity.ManagedStopTable
import com.media.bus.stop.grade.entity.StopGradeTable
import com.media.bus.stop.grade.entity.enums.GradeTableStatus
import com.media.bus.stop.grade.entity.enums.ManagedStopStatus
import org.jetbrains.exposed.v1.core.JoinType
import org.jetbrains.exposed.v1.core.Op
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.inSubQuery
import org.jetbrains.exposed.v1.jdbc.select

/** 부킹할 수 있는 정류장(관리 중이고 적용 중인 등급표에 등급이 있는 정류장) 조건. 회원용 목록과 지도가 DB에서 거를 때 쓴다 */
internal fun bookableStopPredicate(): Op<Boolean> {
    val bookable = ManagedStopTable
        .join(StopGradeTable, JoinType.INNER, additionalConstraint = { ManagedStopTable.id eq StopGradeTable.managedStopId })
        .join(GradeTableTable, JoinType.INNER, additionalConstraint = { StopGradeTable.gradeTableId eq GradeTableTable.id })
        .select(ManagedStopTable.stopId)
        .where { (ManagedStopTable.status eq ManagedStopStatus.ACTIVE) and (GradeTableTable.status eq GradeTableStatus.CURRENT) }

    return StopTable.id inSubQuery bookable
}
