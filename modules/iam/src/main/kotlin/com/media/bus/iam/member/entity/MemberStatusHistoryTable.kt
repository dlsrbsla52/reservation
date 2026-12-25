package com.media.bus.iam.member.entity

import com.media.bus.common.entity.common.BaseTable
import com.media.bus.common.entity.common.createdAtColumn
import com.media.bus.iam.member.entity.enumerated.MemberStatus
import org.jetbrains.exposed.v1.core.ReferenceOption

/** 회원 상태 변경 이력 테이블 정의 */
object MemberStatusHistoryTable : BaseTable("auth.member_status_history") {

    val memberId = reference("member_id", MemberTable, onDelete = ReferenceOption.CASCADE)
    val previousStatus = enumerationByName<MemberStatus>("previous_status", 20)
    val newStatus = enumerationByName<MemberStatus>("new_status", 20)
    val reason = varchar("reason", 500)
    val changedBy = reference("changed_by", MemberTable)
    val createdAt = createdAtColumn()
}
