package com.media.bus.iam.partner.facade

import com.media.bus.common.exceptions.BusinessException
import com.media.bus.common.result.type.CommonResult
import com.media.bus.iam.audit.AuditAction
import com.media.bus.iam.audit.AuditTargetType
import com.media.bus.iam.audit.service.AuditLogService
import com.media.bus.iam.partner.dto.BookingConfirmConflict
import com.media.bus.iam.partner.dto.BookingConfirmFailure
import com.media.bus.iam.partner.dto.BookingConfirmItem
import com.media.bus.iam.partner.dto.BookingConfirmResponse
import com.media.bus.iam.partner.dto.ConfirmPartnerBookingsRequest
import com.media.bus.iam.partner.dto.UpdatePartnerBookingConfirmRequest
import com.media.bus.iam.partner.service.BookingAgencyService
import com.media.bus.iam.partner.service.PartnerContextService
import com.media.bus.iam.port.BookingStopLookupPort
import com.media.bus.iam.port.PartnerBookingAdminPort
import com.media.bus.iam.port.dto.booking.BookingConfirmCommand
import com.media.bus.iam.port.dto.booking.BookingConfirmFailureInfo
import com.media.bus.iam.port.dto.booking.BookingConfirmGroupInfo
import com.media.bus.iam.port.dto.booking.BookingConfirmOutcome
import com.media.bus.iam.port.dto.booking.BookingConfirmOverrideCommand
import com.media.bus.iam.port.dto.booking.BookingConfirmUpdateCommand
import com.media.bus.iam.port.dto.booking.BookingConfirmUpdateOutcome
import com.media.bus.iam.sales.service.SalesCalendar
import org.springframework.stereotype.Service
import java.util.*

/** 부킹 확정 Facade. 미리 확인·확정·확정 정보 수정을 묶음 전체로 처리하고, 바꾼 묶음마다 감사 로그를 한 줄 남긴다 */
@Service
class AdminBookingConfirmFacade(
    private val bookingPort: PartnerBookingAdminPort,
    private val bookingStopLookupPort: BookingStopLookupPort,
    private val partnerContextService: PartnerContextService,
    private val bookingAgencyService: BookingAgencyService,
    private val auditLogService: AuditLogService,
    private val salesCalendar: SalesCalendar,
) {

    /** 정류장 값과 단가를 채우고 거래 중지를 확인해 reservation의 미리 확인과 합친다. 아무것도 저장하지 않는다 */
    fun checkConfirm(request: ConfirmPartnerBookingsRequest): BookingConfirmResponse {
        val prepared = prepareConfirm(request)

        return confirmResponse(prepared, bookingPort.checkConfirm(prepared.command))
    }

    /** 거래 중지에 걸린 건이 없을 때만 reservation에 확정을 맡기고, 걸리면 미리 확인과 합쳐 confirmed=false로 돌려준다 */
    fun confirm(adminId: UUID, request: ConfirmPartnerBookingsRequest): BookingConfirmResponse {
        val prepared = prepareConfirm(request)

        if (prepared.agencyRefusals.isNotEmpty()) return confirmResponse(prepared, bookingPort.checkConfirm(prepared.command))

        val outcome = bookingPort.confirm(adminId, prepared.command)

        if (outcome is BookingConfirmOutcome.Confirmed) {
            val command = prepared.command
            auditLogService.adminAction(
                adminId,
                AuditAction.PARTNER_BOOKING_CONFIRM,
                AuditTargetType.BOOKING_CONFIRM_GROUP,
                outcome.groupId,
                "bookingIds" to command.bookingIds.map(UUID::toString),
                "contractTargetId" to command.contractTargetId.toString(),
                "contractStartDate" to command.contractStartDate.toString(),
                "contractEndDate" to command.contractEndDate.toString(),
                "paymentType" to command.paymentType,
            )
        }

        return confirmResponse(prepared, outcome)
    }

    /** 계약 겹침만 다시 본다. 거래 중지·등급·단가는 보지 않는다 */
    fun updateConfirm(adminId: UUID, request: UpdatePartnerBookingConfirmRequest): BookingConfirmResponse {
        val command = BookingConfirmUpdateCommand(
            bookingIds = request.bookingIds,
            contractTargetId = request.contractTargetId,
            bookingDate = request.bookingDate,
            contractStartDate = request.contractStartDate,
            contractEndDate = request.contractEndDate,
            paymentType = request.paymentType,
            items = request.items.orEmpty().map { BookingConfirmOverrideCommand(it.bookingId, it.unitPrice, it.regionName) },
        )

        return when (val outcome = bookingPort.updateConfirm(adminId, command)) {
            is BookingConfirmUpdateOutcome.Updated -> {
                auditLogService.adminAction(
                    adminId,
                    AuditAction.PARTNER_BOOKING_CONFIRM_UPDATE,
                    AuditTargetType.BOOKING_CONFIRM_GROUP,
                    outcome.groupId,
                    "bookingIds" to command.bookingIds.map(UUID::toString),
                    "before" to outcome.previousGroups.map(::groupValues),
                    "after" to groupValues(
                        BookingConfirmGroupInfo(
                            groupId = outcome.groupId,
                            contractTargetId = command.contractTargetId,
                            bookingDate = command.bookingDate,
                            contractStartDate = command.contractStartDate,
                            contractEndDate = command.contractEndDate,
                            paymentType = command.paymentType,
                        ),
                    ),
                )

                BookingConfirmResponse(true, outcome.groupId, emptyList(), emptyList())
            }

            is BookingConfirmUpdateOutcome.Rejected -> BookingConfirmResponse(false, null, emptyList(), toFailures(outcome.failures))
        }
    }

    /** 요청의 items를 확인하고, 부킹과 정류장 값을 묶음으로 읽어 부킹마다 item을 채운다. 단가 기준일은 오늘(한국)이다 */
    private fun prepareConfirm(request: ConfirmPartnerBookingsRequest): PreparedConfirm {
        val requested = request.items.orEmpty()
        val requestedIds = requested.map { it.bookingId }

        if (requestedIds.toSet().size != requestedIds.size || !request.bookingIds.containsAll(requestedIds)) {
            throw BusinessException(CommonResult.VALIDATION_FAIL)
        }

        val bookings = bookingPort.findBookingsByIds(request.bookingIds).associateBy { it.bookingId }
        val agencies = bookingAgencyService.findByIds(bookings.values.map { it.agencyId }.toSet())
        val values = bookingStopLookupPort.findConfirmValues(bookings.values.map { it.stopId }.toSet(), salesCalendar.today())
        val requestedById = requested.associateBy { it.bookingId }
        val items = request.bookingIds.map { id ->
            BookingConfirmItems.toCommand(id, bookings[id]?.let { values[it.stopId] }, requestedById[id])
        }
        val agencyRefusals = bookings.values
            .mapNotNull { booking ->
                BookingApprovalRules.tradingAgency(agencies[booking.agencyId])
                    ?.let { BookingConfirmFailureInfo(booking.bookingId, booking.stopName, it.code, it.message, emptyList()) }
            }
            .associateBy { it.bookingId }
        val command = BookingConfirmCommand(
            bookingIds = request.bookingIds,
            contractTargetId = request.contractTargetId,
            bookingDate = request.bookingDate,
            contractStartDate = request.contractStartDate,
            contractEndDate = request.contractEndDate,
            paymentType = request.paymentType,
            items = items,
        )

        return PreparedConfirm(command, agencyRefusals)
    }

    private fun confirmResponse(prepared: PreparedConfirm, outcome: BookingConfirmOutcome): BookingConfirmResponse {
        val merged = BookingConfirmItems.mergeFailures(
            bookingIds = prepared.command.bookingIds,
            reservationFailures = (outcome as? BookingConfirmOutcome.Rejected)?.failures.orEmpty(),
            agencyRefusals = prepared.agencyRefusals,
        )
        val confirmed = outcome is BookingConfirmOutcome.Confirmed && merged.isEmpty()

        return BookingConfirmResponse(
            confirmed = confirmed,
            confirmGroupId = (outcome as? BookingConfirmOutcome.Confirmed)?.groupId?.takeIf { confirmed },
            items = prepared.command.items.map {
                BookingConfirmItem(it.bookingId, it.arsNo, it.stopName.orEmpty(), it.grade, it.unitPrice, it.unitPriceSource, it.regionName)
            },
            failures = toFailures(merged),
        )
    }

    /** 겹친 계약의 계약자는 회원 이름, 회원이 없으면 계약 이름이다. 커밋된 확정이 실패로 보이지 않게 실패가 없으면 조회하지 않는다 */
    private fun toFailures(failures: List<BookingConfirmFailureInfo>): List<BookingConfirmFailure> {
        if (failures.isEmpty()) return emptyList()

        val names = partnerContextService.findNames(failures.flatMap { failure -> failure.conflicts.mapNotNull { it.memberId } }.toSet())

        return failures.map { failure ->
            BookingConfirmFailure(
                bookingId = failure.bookingId,
                stopName = failure.stopName,
                errorCode = failure.errorCode,
                message = failure.message,
                conflicts = failure.conflicts.map {
                    BookingConfirmConflict(it.contractId, it.memberId?.let(names::get) ?: it.contractName, it.startDate, it.endDate)
                },
            )
        }
    }

    private fun groupValues(group: BookingConfirmGroupInfo): Map<String, String> = mapOf(
        "groupId" to group.groupId.toString(),
        "contractTargetId" to group.contractTargetId.toString(),
        "bookingDate" to group.bookingDate.toString(),
        "contractStartDate" to group.contractStartDate.toString(),
        "contractEndDate" to group.contractEndDate.toString(),
        "paymentType" to group.paymentType,
    )

    /** 확정 요청에서 채운 명령과 iam이 거절한 건(거래 중지) */
    private data class PreparedConfirm(
        val command: BookingConfirmCommand,
        val agencyRefusals: Map<UUID, BookingConfirmFailureInfo>,
    )
}
