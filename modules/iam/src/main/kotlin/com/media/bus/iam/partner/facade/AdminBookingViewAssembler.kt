package com.media.bus.iam.partner.facade

import com.media.bus.common.web.wrapper.PageResult
import com.media.bus.iam.partner.dto.AdminBookingConfirmation
import com.media.bus.iam.partner.dto.AdminPartnerBooking
import com.media.bus.iam.partner.dto.AdminPartnerBookingDetail
import com.media.bus.iam.partner.dto.AdminPartnerBookingHistory
import com.media.bus.iam.partner.service.BookingAgency
import com.media.bus.iam.partner.service.BookingAgencyService
import com.media.bus.iam.partner.service.PartnerContextService
import com.media.bus.iam.port.StopAdminPort
import com.media.bus.iam.port.dto.booking.BookingConfirmationInfo
import com.media.bus.iam.port.dto.booking.PartnerBookingDetailInfo
import com.media.bus.iam.port.dto.booking.PartnerBookingInfo
import com.media.bus.iam.port.dto.stop.ManagedStopInfo
import com.media.bus.iam.port.dto.stop.StopInfo
import org.springframework.stereotype.Component
import java.util.*

/** 부킹에 회사·직원 이름과 정류장 값을 붙여 관리자 응답으로 바꾼다 */
@Component
class AdminBookingViewAssembler(
    private val stopAdminPort: StopAdminPort,
    private val partnerContextService: PartnerContextService,
    private val bookingAgencyService: BookingAgencyService,
) {

    /** 회사·직원 이름과 정류장 값은 한 쪽에 한 번씩 묶어 읽는다 */
    fun toPage(bookings: PageResult<PartnerBookingInfo>): PageResult<AdminPartnerBooking> {
        val lookup = lookup(bookings.items)

        return bookings.map { toBooking(it, lookup) }
    }

    fun toDetail(detail: PartnerBookingDetailInfo): AdminPartnerBookingDetail {
        val lookup = lookup(listOf(detail.booking), detail.history.mapNotNull { it.actorId })

        return AdminPartnerBookingDetail(
            booking = toBooking(detail.booking, lookup),
            history = detail.history.map {
                AdminPartnerBookingHistory(
                    action = it.action,
                    fromStatus = it.fromStatus,
                    toStatus = it.toStatus,
                    reason = it.reason,
                    holdExpiresAt = it.holdExpiresAt,
                    actorType = it.actorType,
                    actorId = it.actorId,
                    actorName = it.actorId?.let(lookup.names::get),
                    createdAt = it.createdAt,
                )
            },
        )
    }

    fun toConfirmation(confirmation: BookingConfirmationInfo) = AdminBookingConfirmation(
        groupId = confirmation.groupId,
        contractTargetId = confirmation.contractTargetId,
        contractTargetName = confirmation.contractTargetName,
        bookingDate = confirmation.bookingDate,
        contractStartDate = confirmation.contractStartDate,
        contractEndDate = confirmation.contractEndDate,
        paymentType = confirmation.paymentType,
        grade = confirmation.grade,
        unitPrice = confirmation.unitPrice,
        unitPriceSource = confirmation.unitPriceSource,
        regionName = confirmation.regionName,
        creativeNote = confirmation.notes.creativeNote,
        reportNote = confirmation.notes.reportNote,
        replacementNote = confirmation.notes.replacementNote,
        note = confirmation.notes.note,
    )

    /** 부킹들의 회사, 신청 직원과 [actorIds]의 이름, 정류장, 등급, 지역 이름을 한 번씩 읽는다 */
    private fun lookup(bookings: List<PartnerBookingInfo>, actorIds: Collection<UUID> = emptyList()): BookingLookup {
        val stopIds = bookings.map { it.stopId }.toSet()

        return BookingLookup(
            agencies = bookingAgencyService.findByIds(bookings.map { it.agencyId }.toSet()),
            names = partnerContextService.findNames(bookings.map { it.requesterId }.toSet() + actorIds),
            stops = stopAdminPort.getStopsByPks(stopIds).associateBy { it.id },
            managed = stopAdminPort.getManagedStopInfos(stopIds),
            regionNames = stopAdminPort.getRegionNames(stopIds),
        )
    }

    private fun toBooking(booking: PartnerBookingInfo, lookup: BookingLookup): AdminPartnerBooking {
        val stop = lookup.stops[booking.stopId]

        return AdminPartnerBooking(
            bookingId = booking.bookingId,
            bookingGroupId = booking.bookingGroupId,
            agencyId = booking.agencyId,
            agencyName = lookup.agencies[booking.agencyId]?.name.orEmpty(),
            requesterId = booking.requesterId,
            requesterName = lookup.names[booking.requesterId].orEmpty(),
            stopId = booking.stopId,
            standardStopId = stop?.stopId.orEmpty(),
            arsNo = booking.arsNo,
            stopName = booking.stopName,
            xCrd = stop?.xCrd,
            yCrd = stop?.yCrd,
            salesGrade = lookup.managed[booking.stopId]?.grade,
            regionName = lookup.regionNames[booking.stopId],
            status = booking.status,
            desiredStartDate = booking.desiredStartDate,
            contractMonths = booking.contractMonths,
            advertiserName = booking.advertiserName,
            contactName = booking.contactName,
            contactPhone = booking.contactPhone,
            contactEmail = booking.contactEmail,
            memo = booking.memo,
            createdAt = booking.createdAt,
            holdExpiresAt = booking.holdExpiresAt,
            decisionReason = booking.decisionReason,
            confirmation = booking.confirmation?.let(::toConfirmation),
        )
    }

    /** 부킹 목록을 채우는 데 쓰는 묶음 조회 결과 */
    private data class BookingLookup(
        val agencies: Map<UUID, BookingAgency>,
        val names: Map<UUID, String>,
        val stops: Map<UUID, StopInfo>,
        val managed: Map<UUID, ManagedStopInfo>,
        val regionNames: Map<UUID, String>,
    )
}
