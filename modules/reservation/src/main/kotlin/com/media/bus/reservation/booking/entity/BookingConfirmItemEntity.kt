package com.media.bus.reservation.booking.entity

import com.media.bus.reservation.booking.dto.ConfirmNotes
import com.media.bus.reservation.booking.entity.enums.UnitPriceSource
import org.jetbrains.exposed.v1.core.dao.id.CompositeID
import org.jetbrains.exposed.v1.core.dao.id.EntityID
import org.jetbrains.exposed.v1.dao.CompositeEntity
import org.jetbrains.exposed.v1.dao.CompositeEntityClass
import java.math.BigDecimal
import java.time.OffsetDateTime
import java.util.*

/** 확정 줄 Exposed DAO 엔티티. 키는 (그룹, 부킹)이다 */
class BookingConfirmItemEntity(
    id: EntityID<CompositeID>,
) : CompositeEntity(id) {

    companion object : CompositeEntityClass<BookingConfirmItemEntity>(BookingConfirmItemTable) {

        /** 확정 줄 한 줄을 만든다. 확정 정보를 고칠 때도 새 그룹에 새 줄을 만든다 */
        fun create(
            groupId: UUID,
            reservationId: UUID,
            standardStopId: String,
            arsNo: String?,
            stopName: String,
            grade: String,
            unitPrice: BigDecimal,
            unitPriceSource: UnitPriceSource,
            regionName: String?,
            creativeNote: String?,
            reportNote: String?,
            replacementNote: String?,
            note: String?,
            updatedBy: UUID,
        ): BookingConfirmItemEntity {
            val key = CompositeID {
                it[BookingConfirmItemTable.groupId] = groupId
                it[BookingConfirmItemTable.reservationId] = reservationId
            }

            return new(key) {
                this.standardStopId = standardStopId
                this.arsNo = arsNo
                this.stopName = stopName
                this.grade = grade
                this.unitPrice = unitPrice
                this.unitPriceSource = unitPriceSource
                this.regionName = regionName
                this.creativeNote = creativeNote
                this.reportNote = reportNote
                this.replacementNote = replacementNote
                this.note = note
                this.updatedBy = updatedBy
            }
        }
    }

    val groupId by BookingConfirmItemTable.groupId
    val reservationId by BookingConfirmItemTable.reservationId

    var standardStopId by BookingConfirmItemTable.standardStopId
        private set
    var arsNo by BookingConfirmItemTable.arsNo
        private set
    var stopName by BookingConfirmItemTable.stopName
        private set
    var grade by BookingConfirmItemTable.grade
        private set
    var unitPrice by BookingConfirmItemTable.unitPrice
        private set
    var unitPriceSource by BookingConfirmItemTable.unitPriceSource
        private set
    var regionName by BookingConfirmItemTable.regionName
        private set
    var creativeNote by BookingConfirmItemTable.creativeNote
        private set
    var reportNote by BookingConfirmItemTable.reportNote
        private set
    var replacementNote by BookingConfirmItemTable.replacementNote
        private set
    var note by BookingConfirmItemTable.note
        private set
    var updatedBy by BookingConfirmItemTable.updatedBy
        private set
    var updatedAt by BookingConfirmItemTable.updatedAt
        private set

    val notes: ConfirmNotes
        get() = ConfirmNotes(creativeNote, reportNote, replacementNote, note)

    /** 글자 칸 넷을 보낸 값으로 바꾸고(null이면 비운다) 값이 바뀐 칸 이름을 돌려준다. 바뀐 칸이 없으면 고친 관리자와 일시도 그대로다 */
    fun changeNotes(
        notes: ConfirmNotes,
        updatedBy: UUID,
        now: OffsetDateTime,
    ): List<String> {
        val changed = listOfNotNull(
            "creativeNote".takeIf { creativeNote != notes.creativeNote },
            "reportNote".takeIf { reportNote != notes.reportNote },
            "replacementNote".takeIf { replacementNote != notes.replacementNote },
            "note".takeIf { note != notes.note },
        )

        if (changed.isEmpty()) return changed

        creativeNote = notes.creativeNote
        reportNote = notes.reportNote
        replacementNote = notes.replacementNote
        note = notes.note
        this.updatedBy = updatedBy
        updatedAt = now

        return changed
    }
}
