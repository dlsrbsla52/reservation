package com.media.bus.app.adapter

import com.media.bus.common.web.wrapper.PageResult
import com.media.bus.iam.port.PartnerBookingAdminPort
import com.media.bus.iam.port.dto.booking.BookingConfirmCommand
import com.media.bus.iam.port.dto.booking.BookingConfirmConflictInfo
import com.media.bus.iam.port.dto.booking.BookingConfirmFailureInfo
import com.media.bus.iam.port.dto.booking.BookingConfirmGroupInfo
import com.media.bus.iam.port.dto.booking.BookingConfirmNotesChangeInfo
import com.media.bus.iam.port.dto.booking.BookingConfirmNotesInfo
import com.media.bus.iam.port.dto.booking.BookingConfirmOutcome
import com.media.bus.iam.port.dto.booking.BookingConfirmUpdateCommand
import com.media.bus.iam.port.dto.booking.BookingConfirmUpdateOutcome
import com.media.bus.iam.port.dto.booking.PartnerBookingDetailInfo
import com.media.bus.iam.port.dto.booking.PartnerBookingInfo
import com.media.bus.iam.port.dto.booking.PartnerBookingSearch
import com.media.bus.iam.port.dto.booking.PartnerBookingSettingInfo
import com.media.bus.iam.port.dto.reservation.AdminValueChange
import com.media.bus.reservation.booking.dto.BookingConfirmGroupView
import com.media.bus.reservation.booking.dto.ConfirmBookingsCommand
import com.media.bus.reservation.booking.dto.ConfirmFailure
import com.media.bus.reservation.booking.dto.ConfirmItemCommand
import com.media.bus.reservation.booking.dto.ConfirmNotes
import com.media.bus.reservation.booking.dto.ConfirmOverrideCommand
import com.media.bus.reservation.booking.dto.ConfirmResult
import com.media.bus.reservation.booking.dto.ConfirmTerms
import com.media.bus.reservation.booking.dto.ConfirmUpdateResult
import com.media.bus.reservation.booking.dto.PartnerBookingSearchCondition
import com.media.bus.reservation.booking.dto.UpdateConfirmCommand
import com.media.bus.reservation.booking.entity.enums.UnitPriceSource
import com.media.bus.reservation.booking.service.PartnerBookingFacade
import com.media.bus.reservation.contract.pricing.PaymentPlan
import com.media.bus.reservation.reservation.entity.enums.ReservationStatus
import com.media.bus.reservation.support.ValueChange
import org.springframework.stereotype.Component
import java.time.OffsetDateTime
import java.util.*

/** iam 부킹 관리 → reservation 파트너 부킹 Facade 어댑터. 파트너 화면의 ReservationPartnerPort 어댑터와 따로 둔다 */
@Component
class IamPartnerBookingAdminAdapter(
    private val partnerBookingFacade: PartnerBookingFacade,
) : PartnerBookingAdminPort {

    override fun search(
        condition: PartnerBookingSearch,
        page: Int,
        size: Int,
    ): PageResult<PartnerBookingInfo> = callProvider {
        val searchCondition = PartnerBookingSearchCondition(
            status = parseOptionalCode(condition.status, ReservationStatus::fromName),
            agencyId = condition.agencyId,
            bookingGroupId = condition.bookingGroupId,
            keyword = condition.keyword,
            createdFrom = condition.createdFrom,
            createdTo = condition.createdTo,
            confirmGroupId = condition.confirmGroupId,
            endedOnly = condition.endedOnly ?: false,
        )
        partnerBookingFacade.searchForAdmin(searchCondition, page, size).map { it.toBookingInfo() }
    }

    override fun findBooking(bookingId: UUID): PartnerBookingDetailInfo = callProvider {
        val detail = partnerBookingFacade.findDetailForAdmin(bookingId)
        PartnerBookingDetailInfo(
            booking = detail.booking.toBookingInfo(),
            history = detail.history.map { it.toHistoryInfo() },
        )
    }

    override fun findBookingsByIds(bookingIds: Collection<UUID>): List<PartnerBookingInfo> {
        if (bookingIds.isEmpty()) return emptyList()

        return callProvider { partnerBookingFacade.findByIds(bookingIds).map { it.toBookingInfo() } }
    }

    override fun approve(
        adminId: UUID,
        bookingId: UUID,
        reason: String?,
    ): AdminValueChange = callProvider { toChange(partnerBookingFacade.approve(adminId, bookingId, reason)) }

    override fun checkConfirm(command: BookingConfirmCommand): BookingConfirmOutcome =
        callProvider { toOutcome(partnerBookingFacade.checkConfirm(toCommand(command))) }

    override fun confirm(adminId: UUID, command: BookingConfirmCommand): BookingConfirmOutcome =
        callProvider { toOutcome(partnerBookingFacade.confirm(adminId, toCommand(command))) }

    override fun updateConfirm(adminId: UUID, command: BookingConfirmUpdateCommand): BookingConfirmUpdateOutcome = callProvider {
        val updateCommand = UpdateConfirmCommand(
            bookingIds = command.bookingIds,
            terms = ConfirmTerms(
                contractTargetId = command.contractTargetId,
                bookingDate = command.bookingDate,
                contractStartDate = command.contractStartDate,
                contractEndDate = command.contractEndDate,
                paymentType = parseCode(command.paymentType, PaymentPlan::fromName),
            ),
            items = command.items.map { ConfirmOverrideCommand(it.bookingId, it.unitPrice, it.regionName) },
        )

        when (val result = partnerBookingFacade.updateConfirm(adminId, updateCommand)) {
            is ConfirmUpdateResult.Updated -> BookingConfirmUpdateOutcome.Updated(result.groupId, result.previousGroups.map(::toGroupInfo))
            is ConfirmUpdateResult.Rejected -> BookingConfirmUpdateOutcome.Rejected(result.failures.map(::toFailureInfo))
        }
    }

    override fun revertConfirm(
        adminId: UUID,
        bookingId: UUID,
        reason: String,
    ): AdminValueChange = callProvider { toChange(partnerBookingFacade.revertConfirm(adminId, bookingId, reason)) }

    override fun updateConfirmNotes(
        adminId: UUID,
        bookingId: UUID,
        notes: BookingConfirmNotesInfo,
    ): BookingConfirmNotesChangeInfo = callProvider {
        val updated = partnerBookingFacade.changeConfirmNotes(
            adminId,
            bookingId,
            ConfirmNotes(notes.creativeNote, notes.reportNote, notes.replacementNote, notes.note),
        )
        val change = updated.change
        BookingConfirmNotesChangeInfo(change.bookingId, change.groupId, change.changedFields, updated.confirmation.toConfirmationInfo())
    }

    override fun reject(
        adminId: UUID,
        bookingId: UUID,
        reason: String,
    ): AdminValueChange = callProvider { toChange(partnerBookingFacade.reject(adminId, bookingId, reason)) }

    override fun cancelApproval(
        adminId: UUID,
        bookingId: UUID,
        reason: String,
    ): AdminValueChange = callProvider { toChange(partnerBookingFacade.cancelApproval(adminId, bookingId, reason)) }

    override fun changeHold(
        adminId: UUID,
        bookingId: UUID,
        holdExpiresAt: OffsetDateTime?,
    ): AdminValueChange = callProvider { toChange(partnerBookingFacade.changeHold(adminId, bookingId, holdExpiresAt)) }

    override fun findSetting(): PartnerBookingSettingInfo = callProvider {
        val setting = partnerBookingFacade.findSetting()
        PartnerBookingSettingInfo(setting.defaultHoldDays, setting.updatedBy, setting.updatedAt)
    }

    override fun updateSetting(adminId: UUID, defaultHoldDays: Int?): AdminValueChange =
        callProvider { toChange(partnerBookingFacade.updateSetting(adminId, defaultHoldDays)) }

    private fun toCommand(command: BookingConfirmCommand) = ConfirmBookingsCommand(
        bookingIds = command.bookingIds,
        terms = ConfirmTerms(
            contractTargetId = command.contractTargetId,
            bookingDate = command.bookingDate,
            contractStartDate = command.contractStartDate,
            contractEndDate = command.contractEndDate,
            paymentType = parseCode(command.paymentType, PaymentPlan::fromName),
        ),
        items = command.items.map {
            ConfirmItemCommand(
                bookingId = it.bookingId,
                standardStopId = it.standardStopId,
                arsNo = it.arsNo,
                stopName = it.stopName,
                grade = it.grade,
                unitPrice = it.unitPrice,
                unitPriceSource = parseOptionalCode(it.unitPriceSource, UnitPriceSource::fromName),
                regionName = it.regionName,
                notes = ConfirmNotes(it.notes.creativeNote, it.notes.reportNote, it.notes.replacementNote, it.notes.note),
            )
        },
    )

    private fun toOutcome(result: ConfirmResult): BookingConfirmOutcome = when (result) {
        is ConfirmResult.Confirmed -> BookingConfirmOutcome.Confirmed(result.groupId)
        is ConfirmResult.Rejected -> BookingConfirmOutcome.Rejected(result.failures.map(::toFailureInfo))
    }

    private fun toFailureInfo(failure: ConfirmFailure) = BookingConfirmFailureInfo(
        bookingId = failure.bookingId,
        stopName = failure.stopName,
        errorCode = failure.errorCode,
        message = failure.message,
        conflicts = failure.conflicts.map {
            BookingConfirmConflictInfo(
                contractId = it.contractId,
                memberId = it.memberId,
                contractName = it.contractName,
                startDate = it.startDate,
                endDate = it.endDate,
            )
        },
    )

    private fun toGroupInfo(group: BookingConfirmGroupView) = BookingConfirmGroupInfo(
        groupId = group.groupId,
        contractTargetId = group.contractTargetId,
        bookingDate = group.bookingDate,
        contractStartDate = group.contractStartDate,
        contractEndDate = group.contractEndDate,
        paymentType = group.paymentType.name,
    )

    private fun toChange(change: ValueChange) = AdminValueChange(change.before, change.after)
}
