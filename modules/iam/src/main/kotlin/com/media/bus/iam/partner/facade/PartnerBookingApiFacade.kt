package com.media.bus.iam.partner.facade

import com.media.bus.common.exceptions.BusinessException
import com.media.bus.common.result.type.CommonResult
import com.media.bus.common.web.wrapper.PageResult
import com.media.bus.iam.partner.dto.*
import com.media.bus.iam.partner.service.PartnerContextService
import com.media.bus.iam.port.BookingStopLookupPort
import com.media.bus.iam.port.ReservationPartnerPort
import com.media.bus.iam.port.StopAdminPort
import com.media.bus.iam.port.dto.booking.PartnerBookingCreateCommand
import com.media.bus.iam.port.dto.booking.PartnerBookingInfo
import com.media.bus.iam.port.dto.booking.StopSlotStateInfo
import com.media.bus.iam.port.dto.stop.StopInfo
import com.media.bus.iam.sales.service.SalesCalendar
import org.springframework.stereotype.Service
import java.time.LocalDate
import java.util.*

/** 파트너 API Facade. 회사는 로그인한 회원에서 정하고 요청 값으로 받지 않는다 */
@Service
class PartnerBookingApiFacade(
    private val partnerContextService: PartnerContextService,
    private val reservationPartnerPort: ReservationPartnerPort,
    private val stopAdminPort: StopAdminPort,
    private val bookingStopLookupPort: BookingStopLookupPort,
    private val salesCalendar: SalesCalendar,
) {

    /** 로그인한 직원과 회사, 동시 부킹 한도와 사용 수, 이 직원이 마지막 신청에 쓴 담당자 */
    fun getMe(memberId: UUID): PartnerMe {
        val partner = partnerContextService.require(memberId)
        val quota = reservationPartnerPort.findQuota(partner.agencyId)
        val lastContact = reservationPartnerPort.findLastContact(partner.agencyId, partner.memberId)

        return PartnerMe(
            memberId = partner.memberId,
            loginId = partner.loginId,
            memberName = partner.memberName,
            agencyId = partner.agencyId,
            agencyName = partner.agencyName,
            bookingLimit = quota.limit,
            bookingCount = quota.used,
            lastContact = lastContact?.let { PartnerContact(it.contactName, it.contactPhone, it.contactEmail) },
        )
    }

    /** startDate가 오늘(한국 날짜)보다 앞이거나 contractMonths가 1~60이 아니면 400이다 */
    fun findStops(
        memberId: UUID,
        keyword: String?,
        startDate: LocalDate,
        contractMonths: Int?,
        page: Int,
        size: Int,
    ): PageResult<PartnerStop> {
        requirePeriod(startDate, contractMonths)
        val partner = partnerContextService.require(memberId)
        val stops = stopAdminPort.getBookableStopPage(keyword, page, size)
        val states = reservationPartnerPort.findSlotStates(stops.items.map { it.stopId }, startDate, partner.agencyId, contractMonths)

        return stops.map { toPartnerStop(it.stopId, it.standardStopId, it.arsNo, it.stopName, states.getValue(it.stopId)) }
    }

    /** 9자리 정류장 ID나 4·5자리 번호(4자리는 앞에 0을 채움)와 정확히 맞는 부킹 가능 정류장. 없으면 빈 목록, 형식이 틀리면 400이다 */
    fun checkStop(
        memberId: UUID,
        code: String,
        startDate: LocalDate,
        contractMonths: Int?,
    ): List<PartnerStop> {
        val stopCode = normalizeStopCode(code)
        requirePeriod(startDate, contractMonths)
        val partner = partnerContextService.require(memberId)
        val matched = findByCode(stopCode)
        val managed = bookingStopLookupPort.getManagedStopInfos(matched.map { it.id })
        val bookable = matched.filter { managed[it.id]?.bookable == true }.sortedWith(compareBy({ it.stopName }, { it.stopId }))

        if (bookable.isEmpty()) return emptyList()

        val states = reservationPartnerPort.findSlotStates(bookable.map { it.id }, startDate, partner.agencyId, contractMonths)

        return bookable.map { toPartnerStop(it.id, it.stopId, it.arsNo, it.stopName, states.getValue(it.id)) }
    }

    /** 지금 잡혀 있거나 계약이 끝나지 않은 정류장. 다른 회사 것도 상태와 광고 종료일을 돌려준다 */
    fun findBoard(
        memberId: UUID,
        keyword: String?,
        page: Int,
        size: Int,
    ): PageResult<PartnerBoardStop> {
        val partner = partnerContextService.require(memberId)

        val board = reservationPartnerPort.findBoard(keyword, partner.agencyId, page, size)
        val stops = bookingStopLookupPort.findBookingStops(board.items.map { it.stopId }.toSet())

        return board.map {
            PartnerBoardStop(it.stopId, it.arsNo, it.stopName, it.ours, it.status, it.adEndDate, stops[it.stopId]?.regionName)
        }
    }

    /** 구역과 상관없이 신청한다. 결과는 요청 순서이고, 모두 없는 정류장이거나 부킹할 수 없는 정류장이면 bookingGroupId가 없다 */
    fun create(memberId: UUID, request: CreatePartnerBookingRequest): PartnerBookingCreateResponse {
        if (request.desiredStartDate < salesCalendar.today()) throw BusinessException(CommonResult.VALIDATION_FAIL)

        val partner = partnerContextService.require(memberId)
        val created = reservationPartnerPort.create(
            PartnerBookingCreateCommand(
                agencyId = partner.agencyId,
                requesterId = partner.memberId,
                stopIds = request.stopIds,
                desiredStartDate = request.desiredStartDate,
                contractMonths = request.contractMonths,
                advertiserName = request.advertiserName,
                contactName = request.contactName,
                contactPhone = request.contactPhone,
                contactEmail = request.contactEmail,
                memo = request.memo,
                stopContractMonths = request.stopContractMonths.orEmpty(),
            ),
        )
        val successCount = created.results.count { it.success }

        return PartnerBookingCreateResponse(
            bookingGroupId = created.bookingGroupId,
            successCount = successCount,
            failureCount = created.results.size - successCount,
            results = created.results,
        )
    }

    /** 우리 회사 부킹을 최신순으로 돌려준다. 동료가 신청한 것도 나온다 */
    fun findBookings(
        memberId: UUID,
        keyword: String?,
        status: String?,
        page: Int,
        size: Int,
    ): PageResult<PartnerBooking> {
        val partner = partnerContextService.require(memberId)
        val bookings = reservationPartnerPort.findBookings(partner.agencyId, keyword, status, page, size)
        val names = partnerContextService.findNames(bookings.items.map { it.requesterId }.toSet())

        return bookings.map { toPartnerBooking(it, names) }
    }

    /** 우리 회사 부킹 상세. 이력에는 처리한 관리자가 누구인지 담지 않는다 */
    fun findBooking(memberId: UUID, bookingId: UUID): PartnerBookingDetail {
        val partner = partnerContextService.require(memberId)
        val detail = reservationPartnerPort.findBooking(partner.agencyId, bookingId)
        val names = partnerContextService.findNames(setOf(detail.booking.requesterId))

        return PartnerBookingDetail(
            booking = toPartnerBooking(detail.booking, names),
            history = detail.history.map { PartnerBookingHistory(it.action, it.reason, it.holdExpiresAt, it.actorType, it.createdAt) },
        )
    }

    /** 우리 회사의 가부킹 신청을 취소한다. 동료가 신청한 것도 취소할 수 있다 */
    fun cancel(memberId: UUID, bookingId: UUID) {
        val partner = partnerContextService.require(memberId)
        reservationPartnerPort.cancel(partner.agencyId, partner.memberId, bookingId)
    }

    private fun requirePeriod(startDate: LocalDate, contractMonths: Int?) {
        if (startDate < salesCalendar.today() || (contractMonths != null && contractMonths !in CONTRACT_MONTHS)) {
            throw BusinessException(CommonResult.VALIDATION_FAIL)
        }
    }

    /** 9자리 정류장 ID와 5자리 번호는 그대로, 4자리 번호는 앞에 0을 채운다. 그 밖은 400이다 */
    private fun normalizeStopCode(code: String): String = when {
        STANDARD_STOP_ID.matches(code) || ARS_NO.matches(code) -> code
        FOUR_DIGIT_ARS_NO.matches(code) -> "0$code"
        else -> throw BusinessException(CommonResult.VALIDATION_FAIL)
    }

    private fun findByCode(code: String): List<StopInfo> =
        if (STANDARD_STOP_ID.matches(code)) stopAdminPort.getStopByStopId(code) else stopAdminPort.getStopsByArsNo(code)

    private fun toPartnerStop(
        stopId: UUID,
        standardStopId: String,
        arsNo: String?,
        stopName: String,
        slot: StopSlotStateInfo,
    ) = PartnerStop(stopId, standardStopId, arsNo, stopName, slot.state, slot.booking)

    private fun toPartnerBooking(booking: PartnerBookingInfo, names: Map<UUID, String>) = PartnerBooking(
        bookingId = booking.bookingId,
        bookingGroupId = booking.bookingGroupId,
        stopId = booking.stopId,
        arsNo = booking.arsNo,
        stopName = booking.stopName,
        status = booking.status,
        desiredStartDate = booking.desiredStartDate,
        contractMonths = booking.contractMonths,
        advertiserName = booking.advertiserName,
        contactName = booking.contactName,
        contactPhone = booking.contactPhone,
        contactEmail = booking.contactEmail,
        memo = booking.memo,
        requesterName = names[booking.requesterId].orEmpty(),
        createdAt = booking.createdAt,
        holdExpiresAt = booking.holdExpiresAt,
        decisionReason = booking.decisionReason,
        confirmation = booking.confirmation?.let {
            PartnerBookingConfirmation(it.contractStartDate, it.contractEndDate, it.contractTargetName)
        },
    )

    private companion object {

        val CONTRACT_MONTHS = 1..60

        val STANDARD_STOP_ID = Regex("[0-9]{9}")

        val ARS_NO = Regex("[0-9]{5}")

        val FOUR_DIGIT_ARS_NO = Regex("[0-9]{4}")
    }
}
