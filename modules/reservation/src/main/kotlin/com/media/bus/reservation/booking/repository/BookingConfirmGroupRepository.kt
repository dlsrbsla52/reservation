package com.media.bus.reservation.booking.repository

import com.media.bus.reservation.booking.dto.BookingConfirmGroupView
import com.media.bus.reservation.booking.dto.BookingConfirmationView
import com.media.bus.reservation.booking.dto.ConfirmNotes
import com.media.bus.reservation.booking.entity.BookingConfirmGroupTable
import com.media.bus.reservation.booking.entity.BookingConfirmItemEntity
import com.media.bus.reservation.booking.entity.BookingConfirmItemTable
import com.media.bus.reservation.contracttarget.entity.ContractTargetTable
import org.jetbrains.exposed.v1.core.JoinType
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.inList
import org.jetbrains.exposed.v1.jdbc.select
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.springframework.stereotype.Repository
import org.springframework.transaction.annotation.Propagation
import org.springframework.transaction.annotation.Transactional
import java.util.*

/** 확정 그룹과 확정 줄 조회 저장소 */
@Repository
class BookingConfirmGroupRepository {

    /** 확정 그룹마다 기간·대상·납부 방식. 없는 그룹은 빠진다 */
    @Transactional(readOnly = true)
    fun findGroups(groupIds: Collection<UUID>): Map<UUID, BookingConfirmGroupView> {
        if (groupIds.isEmpty()) return emptyMap()

        return BookingConfirmGroupTable
            .select(
                BookingConfirmGroupTable.id,
                BookingConfirmGroupTable.contractTargetId,
                BookingConfirmGroupTable.bookingDate,
                BookingConfirmGroupTable.contractStartDate,
                BookingConfirmGroupTable.contractEndDate,
                BookingConfirmGroupTable.paymentType,
            )
            .where { BookingConfirmGroupTable.id inList groupIds }
            .associate { row ->
                val groupId = row[BookingConfirmGroupTable.id].value
                groupId to BookingConfirmGroupView(
                    groupId = groupId,
                    contractTargetId = row[BookingConfirmGroupTable.contractTargetId],
                    bookingDate = row[BookingConfirmGroupTable.bookingDate],
                    contractStartDate = row[BookingConfirmGroupTable.contractStartDate],
                    contractEndDate = row[BookingConfirmGroupTable.contractEndDate],
                    paymentType = row[BookingConfirmGroupTable.paymentType],
                )
            }
    }

    /** 부킹마다 지금 그룹의 확정 줄. [groupIdsByBooking]은 부킹 ID → 지금 그룹 ID이고, 줄이 없으면 빠진다. 부킹 행을 잠근 뒤에 읽는다 */
    @Transactional(propagation = Propagation.MANDATORY)
    fun findCurrentItems(groupIdsByBooking: Map<UUID, UUID>): Map<UUID, BookingConfirmItemEntity> {
        if (groupIdsByBooking.isEmpty()) return emptyMap()

        return BookingConfirmItemEntity.find {
            (BookingConfirmItemTable.reservationId inList groupIdsByBooking.keys) and
                (BookingConfirmItemTable.groupId inList groupIdsByBooking.values.toSet())
        }
            .filter { groupIdsByBooking[it.reservationId.value] == it.groupId.value }
            .associateBy { it.reservationId.value }
    }

    /** 부킹마다 지금 그룹의 값과 그 부킹 줄의 값. [groupIdsByBooking]은 부킹 ID → 지금 그룹 ID이고, 줄이 없으면 빠진다 */
    @Transactional(readOnly = true)
    fun findConfirmations(groupIdsByBooking: Map<UUID, UUID>): Map<UUID, BookingConfirmationView> {
        if (groupIdsByBooking.isEmpty()) return emptyMap()

        return BookingConfirmItemTable
            .join(BookingConfirmGroupTable, JoinType.INNER, BookingConfirmItemTable.groupId, BookingConfirmGroupTable.id)
            .join(ContractTargetTable, JoinType.INNER, BookingConfirmGroupTable.contractTargetId, ContractTargetTable.id)
            .selectAll()
            .where {
                (BookingConfirmItemTable.reservationId inList groupIdsByBooking.keys) and
                    (BookingConfirmItemTable.groupId inList groupIdsByBooking.values.toSet())
            }
            .filter { row -> groupIdsByBooking[row[BookingConfirmItemTable.reservationId].value] == row[BookingConfirmItemTable.groupId].value }
            .associate { row ->
                row[BookingConfirmItemTable.reservationId].value to BookingConfirmationView(
                    groupId = row[BookingConfirmItemTable.groupId].value,
                    contractTargetId = row[BookingConfirmGroupTable.contractTargetId],
                    contractTargetName = row[ContractTargetTable.name],
                    bookingDate = row[BookingConfirmGroupTable.bookingDate],
                    contractStartDate = row[BookingConfirmGroupTable.contractStartDate],
                    contractEndDate = row[BookingConfirmGroupTable.contractEndDate],
                    paymentType = row[BookingConfirmGroupTable.paymentType],
                    standardStopId = row[BookingConfirmItemTable.standardStopId],
                    arsNo = row[BookingConfirmItemTable.arsNo],
                    stopName = row[BookingConfirmItemTable.stopName],
                    grade = row[BookingConfirmItemTable.grade],
                    unitPrice = row[BookingConfirmItemTable.unitPrice],
                    unitPriceSource = row[BookingConfirmItemTable.unitPriceSource],
                    regionName = row[BookingConfirmItemTable.regionName],
                    notes = ConfirmNotes(
                        creativeNote = row[BookingConfirmItemTable.creativeNote],
                        reportNote = row[BookingConfirmItemTable.reportNote],
                        replacementNote = row[BookingConfirmItemTable.replacementNote],
                        note = row[BookingConfirmItemTable.note],
                    ),
                )
            }
    }
}
