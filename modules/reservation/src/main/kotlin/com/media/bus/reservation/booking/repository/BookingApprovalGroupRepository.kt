package com.media.bus.reservation.booking.repository

import com.media.bus.reservation.booking.dto.BookingApprovalView
import com.media.bus.reservation.booking.entity.BookingApprovalGroupTable
import com.media.bus.reservation.contracttarget.entity.ContractTargetTable
import org.jetbrains.exposed.v1.core.JoinType
import org.jetbrains.exposed.v1.core.inList
import org.jetbrains.exposed.v1.jdbc.select
import org.springframework.stereotype.Repository
import org.springframework.transaction.annotation.Transactional
import java.util.*

/** 승인 그룹 조회 저장소 */
@Repository
class BookingApprovalGroupRepository {

    /** 승인 그룹마다 기간과 계약 대상 이름. 없는 그룹은 빠진다 */
    @Transactional(readOnly = true)
    fun findViews(groupIds: Collection<UUID>): Map<UUID, BookingApprovalView> {
        if (groupIds.isEmpty()) return emptyMap()

        return BookingApprovalGroupTable
            .join(ContractTargetTable, JoinType.INNER, BookingApprovalGroupTable.contractTargetId, ContractTargetTable.id)
            .select(
                BookingApprovalGroupTable.id,
                BookingApprovalGroupTable.contractTargetId,
                BookingApprovalGroupTable.contractStartDate,
                BookingApprovalGroupTable.contractEndDate,
                ContractTargetTable.name,
            )
            .where { BookingApprovalGroupTable.id inList groupIds }
            .associate { row ->
                val groupId = row[BookingApprovalGroupTable.id].value
                groupId to BookingApprovalView(
                    groupId = groupId,
                    contractTargetId = row[BookingApprovalGroupTable.contractTargetId],
                    contractTargetName = row[ContractTargetTable.name],
                    contractStartDate = row[BookingApprovalGroupTable.contractStartDate],
                    contractEndDate = row[BookingApprovalGroupTable.contractEndDate],
                )
            }
    }
}
