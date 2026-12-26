package com.media.bus.app.adapter

import com.media.bus.common.web.wrapper.PageResult
import com.media.bus.iam.port.ReservationPartnerPort
import com.media.bus.iam.port.dto.booking.BookingBoardStop
import com.media.bus.iam.port.dto.booking.BookingQuotaInfo
import com.media.bus.iam.port.dto.booking.PartnerBookingContactInfo
import com.media.bus.iam.port.dto.booking.PartnerBookingCreateCommand
import com.media.bus.iam.port.dto.booking.PartnerBookingCreateInfo
import com.media.bus.iam.port.dto.booking.PartnerBookingCreateResult
import com.media.bus.iam.port.dto.booking.PartnerBookingDetailInfo
import com.media.bus.iam.port.dto.booking.PartnerBookingInfo
import com.media.bus.iam.port.dto.booking.PartnerStopBooking
import com.media.bus.iam.port.dto.booking.StopSlotStateInfo
import com.media.bus.reservation.booking.dto.CreatePartnerBookingCommand
import com.media.bus.reservation.booking.dto.SlotState
import com.media.bus.reservation.booking.service.PartnerBookingFacade
import com.media.bus.reservation.reservation.entity.enums.ReservationStatus
import com.media.bus.reservation.reservation.result.ReservationResult
import org.springframework.stereotype.Component
import java.time.LocalDate
import java.util.*

/** iam 파트너 API → reservation 파트너 부킹 어댑터. ReservationPartnerPort만 구현한다 */
@Component
class IamPartnerBookingAdapter(
    private val partnerBookingFacade: PartnerBookingFacade,
) : ReservationPartnerPort {

    override fun create(command: PartnerBookingCreateCommand): PartnerBookingCreateInfo = callProvider {
        val batch = partnerBookingFacade.create(
            CreatePartnerBookingCommand(
                agencyId = command.agencyId,
                requesterId = command.requesterId,
                stopIds = command.stopIds,
                desiredStartDate = command.desiredStartDate,
                contractMonths = command.contractMonths,
                advertiserName = command.advertiserName,
                contactName = command.contactName,
                contactPhone = command.contactPhone,
                contactEmail = command.contactEmail,
                memo = command.memo,
                stopContractMonths = command.stopContractMonths,
            ),
        )
        PartnerBookingCreateInfo(
            bookingGroupId = batch.bookingGroupId.takeUnless { batch.items.all { it.errorCode in NOT_ATTEMPTED_CODES } },
            results = batch.items.map {
                PartnerBookingCreateResult(
                    stopId = it.stopId,
                    success = it.success,
                    bookingId = it.bookingId,
                    holdExpiresAt = it.holdExpiresAt,
                    errorCode = it.errorCode,
                    message = it.message,
                )
            },
        )
    }

    override fun findSlotStates(
        stopIds: Collection<UUID>,
        startDate: LocalDate,
        agencyId: UUID,
        contractMonths: Int?,
    ): Map<UUID, StopSlotStateInfo> {
        if (stopIds.isEmpty()) return emptyMap()

        return callProvider {
            partnerBookingFacade.findSlotStates(stopIds, startDate, agencyId, contractMonths).mapValues { (_, state) -> toSlotState(state) }
        }
    }

    override fun findBoard(
        keyword: String?,
        agencyId: UUID,
        page: Int,
        size: Int,
    ): PageResult<BookingBoardStop> = callProvider {
        partnerBookingFacade.findBoard(keyword, agencyId, page, size).map {
            BookingBoardStop(
                stopId = it.stopId,
                arsNo = it.arsNo,
                stopName = it.stopName,
                ours = it.ours,
                status = it.status.name,
                adEndDate = it.adEndDate,
            )
        }
    }

    override fun findBookings(
        agencyId: UUID,
        keyword: String?,
        status: String?,
        page: Int,
        size: Int,
    ): PageResult<PartnerBookingInfo> = callProvider {
        val parsed = parseOptionalCode(status, ReservationStatus::fromName)
        partnerBookingFacade.findPage(agencyId, keyword, parsed, page, size).map { it.toBookingInfo() }
    }

    override fun findBooking(agencyId: UUID, bookingId: UUID): PartnerBookingDetailInfo = callProvider {
        val detail = partnerBookingFacade.findDetail(agencyId, bookingId)
        PartnerBookingDetailInfo(detail.booking.toBookingInfo(), detail.history.map { it.toHistoryInfo() })
    }

    override fun cancel(
        agencyId: UUID,
        requesterId: UUID,
        bookingId: UUID,
    ) = callProvider { partnerBookingFacade.cancel(agencyId, requesterId, bookingId) }

    override fun findLastContact(agencyId: UUID, requesterId: UUID): PartnerBookingContactInfo? = callProvider {
        partnerBookingFacade.findLastContact(agencyId, requesterId)?.let {
            PartnerBookingContactInfo(
                contactName = it.contactName,
                contactPhone = it.contactPhone,
                contactEmail = it.contactEmail,
            )
        }
    }

    override fun findQuota(agencyId: UUID): BookingQuotaInfo = callProvider {
        val quota = partnerBookingFacade.findQuota(agencyId)
        BookingQuotaInfo(quota.limit, quota.used)
    }

    private fun toSlotState(state: SlotState): StopSlotStateInfo = when (state) {
        SlotState.Available -> StopSlotStateInfo(AVAILABLE, null)
        SlotState.Booked -> StopSlotStateInfo(BOOKED, null)
        is SlotState.Ours -> StopSlotStateInfo(OURS, PartnerStopBooking(state.bookingId, state.status.name, state.holdExpiresAt))
    }

    private companion object {

        const val AVAILABLE = "AVAILABLE"
        const val BOOKED = "BOOKED"
        const val OURS = "OURS"

        val NOT_ATTEMPTED_CODES = setOf(ReservationResult.STOP_NOT_BOOKABLE.code, ReservationResult.STOP_NOT_FOUND.code)
    }
}
