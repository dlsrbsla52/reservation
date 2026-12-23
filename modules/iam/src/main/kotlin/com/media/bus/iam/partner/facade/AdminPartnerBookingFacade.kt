package com.media.bus.iam.partner.facade

import com.media.bus.common.exceptions.BusinessException
import com.media.bus.common.exceptions.ServiceException
import com.media.bus.common.result.Result
import com.media.bus.common.result.type.CommonResult
import com.media.bus.common.web.wrapper.PageResult
import com.media.bus.iam.audit.AuditAction
import com.media.bus.iam.audit.AuditTargetType
import com.media.bus.iam.audit.service.AuditLogService
import com.media.bus.iam.partner.dto.AdminBookingConfirmation
import com.media.bus.iam.partner.dto.AdminPartnerBooking
import com.media.bus.iam.partner.dto.AdminPartnerBookingDetail
import com.media.bus.iam.partner.dto.AdminPartnerBookingHistory
import com.media.bus.iam.partner.dto.BookingConfirmConflict
import com.media.bus.iam.partner.dto.BookingConfirmFailure
import com.media.bus.iam.partner.dto.BookingConfirmItem
import com.media.bus.iam.partner.dto.BookingConfirmResponse
import com.media.bus.iam.partner.dto.BookingProcessResponse
import com.media.bus.iam.partner.dto.BookingProcessResult
import com.media.bus.iam.partner.dto.ChangePartnerBookingHoldRequest
import com.media.bus.iam.partner.dto.ConfirmPartnerBookingItem
import com.media.bus.iam.partner.dto.ConfirmPartnerBookingsRequest
import com.media.bus.iam.partner.dto.PartnerBookingSetting
import com.media.bus.iam.partner.dto.UpdatePartnerBookingConfirmNotesRequest
import com.media.bus.iam.partner.dto.UpdatePartnerBookingConfirmRequest
import com.media.bus.iam.partner.dto.UpdatePartnerBookingSettingRequest
import com.media.bus.iam.partner.service.BookingAgency
import com.media.bus.iam.partner.service.BookingAgencyService
import com.media.bus.iam.partner.service.PartnerContextService
import com.media.bus.iam.port.PartnerBookingAdminPort
import com.media.bus.iam.port.StopAdminPort
import com.media.bus.iam.port.StopConfirmLookupPort
import com.media.bus.iam.port.dto.booking.BookingConfirmCommand
import com.media.bus.iam.port.dto.booking.BookingConfirmFailureInfo
import com.media.bus.iam.port.dto.booking.BookingConfirmItemCommand
import com.media.bus.iam.port.dto.booking.BookingConfirmNotesInfo
import com.media.bus.iam.port.dto.booking.BookingConfirmOutcome
import com.media.bus.iam.port.dto.booking.BookingConfirmOverrideCommand
import com.media.bus.iam.port.dto.booking.BookingConfirmUpdateCommand
import com.media.bus.iam.port.dto.booking.BookingConfirmUpdateOutcome
import com.media.bus.iam.port.dto.booking.BookingConfirmationInfo
import com.media.bus.iam.port.dto.booking.PartnerBookingInfo
import com.media.bus.iam.port.dto.booking.PartnerBookingSearch
import com.media.bus.iam.port.dto.reservation.AdminValueChange
import com.media.bus.iam.port.dto.stop.ManagedStopInfo
import com.media.bus.iam.port.dto.stop.StopConfirmValueInfo
import com.media.bus.iam.port.dto.stop.StopInfo
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import java.math.BigDecimal
import java.time.LocalDate
import java.time.ZoneId
import java.util.*

/** 부킹 관리 Facade. 확정·확정 정보 수정은 묶음 전체로 처리하고 감사 로그를 한 줄 남긴다. 승인·반려·가부킹 취소·되돌리기·기한 변경은 한 건씩 처리한다 */
@Service
class AdminPartnerBookingFacade(
    private val bookingPort: PartnerBookingAdminPort,
    private val stopAdminPort: StopAdminPort,
    private val stopConfirmLookupPort: StopConfirmLookupPort,
    private val partnerContextService: PartnerContextService,
    private val bookingAgencyService: BookingAgencyService,
    private val auditLogService: AuditLogService,
) {

    private val log = LoggerFactory.getLogger(javaClass)

    /** 회사·직원 이름과 정류장 값은 한 쪽에 한 번씩 묶어 읽는다 */
    fun search(
        condition: PartnerBookingSearch,
        page: Int,
        size: Int,
    ): PageResult<AdminPartnerBooking> {
        val bookings = bookingPort.search(condition, page, size)
        val lookup = lookup(bookings.items)

        return bookings.map { toAdminBooking(it, lookup) }
    }

    fun findBooking(bookingId: UUID): AdminPartnerBookingDetail {
        val detail = bookingPort.findBooking(bookingId)
        val lookup = lookup(listOf(detail.booking), detail.history.mapNotNull { it.actorId })

        return AdminPartnerBookingDetail(
            booking = toAdminBooking(detail.booking, lookup),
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

    /** 건마다 거래 중지(A0063)·등급(R0015)을 보고 승인한다. 성공한 건마다 감사 로그를 남긴다 */
    fun approve(
        adminId: UUID,
        bookingIds: List<UUID>,
        reason: String?,
    ): BookingProcessResponse {
        val bookings = bookingPort.findBookingsByIds(bookingIds).associateBy { it.bookingId }
        val agencies = bookingAgencyService.findByIds(bookings.values.map { it.agencyId }.toSet())
        val stops = stopAdminPort.getManagedStopInfos(bookings.values.map { it.stopId }.toSet())
        val refusal = { bookingId: UUID ->
            bookings[bookingId]
                ?.takeIf { it.status == PENDING }
                ?.let { BookingApprovalRules.firstFailure(ApprovalFacts(agencies[it.agencyId], stops[it.stopId])) }
        }

        return processEach(adminId, AuditAction.PARTNER_BOOKING_APPROVE, bookingIds, refusal) { bookingPort.approve(adminId, it, reason) }
    }

    /** 정류장 값과 단가를 채우고 거래 중지를 확인해 reservation의 미리 확인과 합친다. 아무것도 저장하지 않는다 */
    fun checkConfirm(request: ConfirmPartnerBookingsRequest): BookingConfirmResponse {
        val prepared = prepareConfirm(request)

        return confirmResponse(prepared, bookingPort.checkConfirm(prepared.command))
    }

    /** 거래 중지에 걸린 건이 없을 때만 reservation에 확정을 맡기고, 걸리면 미리 확인과 합쳐 confirmed=false로 돌려준다 */
    fun confirm(adminId: UUID, request: ConfirmPartnerBookingsRequest): BookingConfirmResponse {
        val prepared = prepareConfirm(request)

        if (prepared.refusals.isNotEmpty()) return confirmResponse(prepared, bookingPort.checkConfirm(prepared.command))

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
                    "before" to outcome.previousGroups.map {
                        groupValues(it.groupId, it.contractTargetId, it.contractStartDate, it.contractEndDate, it.paymentType)
                    },
                    "after" to groupValues(
                        outcome.groupId,
                        command.contractTargetId,
                        command.contractStartDate,
                        command.contractEndDate,
                        command.paymentType,
                    ),
                )

                BookingConfirmResponse(true, outcome.groupId, emptyList(), emptyList())
            }

            is BookingConfirmUpdateOutcome.Rejected -> BookingConfirmResponse(false, null, emptyList(), toFailures(outcome.failures))
        }
    }

    /** 확정을 가부킹 완료로 되돌린다. 성공한 건마다 감사 로그를 남긴다 */
    fun revertConfirm(
        adminId: UUID,
        bookingIds: List<UUID>,
        reason: String,
    ): BookingProcessResponse =
        processEach(adminId, AuditAction.PARTNER_BOOKING_CONFIRM_REVERT, bookingIds) { bookingPort.revertConfirm(adminId, it, reason) }

    /** 글자 칸 넷을 바꾸고 바뀐 칸 이름만 감사 로그에 남긴다 */
    fun updateConfirmNotes(
        adminId: UUID,
        bookingId: UUID,
        request: UpdatePartnerBookingConfirmNotesRequest,
    ): AdminBookingConfirmation {
        val notes = BookingConfirmNotesInfo(request.creativeNote, request.reportNote, request.replacementNote, request.note)
        val change = bookingPort.updateConfirmNotes(adminId, bookingId, notes)

        if (change.changedFields.isNotEmpty()) {
            auditLogService.adminAction(
                adminId,
                AuditAction.PARTNER_BOOKING_CONFIRM_NOTES_UPDATE,
                AuditTargetType.RESERVATION,
                bookingId,
                "groupId" to change.groupId.toString(),
                "changedFields" to change.changedFields,
            )
        }

        val confirmation = bookingPort.findBooking(bookingId).booking.confirmation

        if (confirmation == null) {
            log.error("[AdminPartnerBookingFacade] 글자 칸을 고친 뒤 확정 정보가 없음: bookingId={}, groupId={}", bookingId, change.groupId)
            throw ServiceException(CommonResult.ERROR)
        }

        return toAdminConfirmation(confirmation)
    }

    fun reject(
        adminId: UUID,
        bookingIds: List<UUID>,
        reason: String,
    ): BookingProcessResponse = processEach(adminId, AuditAction.PARTNER_BOOKING_REJECT, bookingIds) { bookingPort.reject(adminId, it, reason) }

    fun cancelApproval(
        adminId: UUID,
        bookingIds: List<UUID>,
        reason: String,
    ): BookingProcessResponse =
        processEach(adminId, AuditAction.PARTNER_BOOKING_CANCEL_APPROVAL, bookingIds) { bookingPort.cancelApproval(adminId, it, reason) }

    /** noExpiry와 holdExpiresAt이 둘 다 있거나 둘 다 없으면 400이다 */
    fun changeHold(adminId: UUID, request: ChangePartnerBookingHoldRequest): BookingProcessResponse {
        if ((request.noExpiry == true) == (request.holdExpiresAt != null)) throw BusinessException(CommonResult.VALIDATION_FAIL)

        return processEach(adminId, AuditAction.PARTNER_BOOKING_HOLD_CHANGE, request.bookingIds) {
            bookingPort.changeHold(adminId, it, request.holdExpiresAt)
        }
    }

    fun findSetting(): PartnerBookingSetting = bookingPort.findSetting().let {
        PartnerBookingSetting(it.defaultHoldDays == null, it.defaultHoldDays)
    }

    /** noExpiry와 defaultHoldDays가 둘 다 있거나 둘 다 없으면 400이다. 앞뒤 일수를 감사 로그에 남긴다 */
    fun updateSetting(adminId: UUID, request: UpdatePartnerBookingSettingRequest): PartnerBookingSetting {
        if ((request.noExpiry == true) == (request.defaultHoldDays != null)) throw BusinessException(CommonResult.VALIDATION_FAIL)

        val change = bookingPort.updateSetting(adminId, request.defaultHoldDays)

        if (change.before != change.after) {
            auditLogService.adminAction(
                adminId,
                AuditAction.PARTNER_BOOKING_SETTING_CHANGE,
                AuditTargetType.PARTNER_BOOKING_SETTING,
                null,
                "before" to change.before,
                "after" to change.after,
            )
        }

        return PartnerBookingSetting(request.defaultHoldDays == null, request.defaultHoldDays)
    }

    /** 건마다 [refusal]에 걸리면 부르지 않고, 아니면 [run]을 부른다. 업무 예외가 아닌 예외는 그 건만 00100으로 실패시키고 다음 건을 처리한다. 성공한 건마다 감사 로그를 남기고 결과는 요청 순서다 */
    private fun processEach(
        adminId: UUID,
        action: String,
        bookingIds: List<UUID>,
        refusal: (UUID) -> Result? = { null },
        run: (UUID) -> AdminValueChange,
    ): BookingProcessResponse {
        val results = bookingIds.map { bookingId ->
            val refused = refusal(bookingId)

            if (refused != null) {
                failed(bookingId, refused)
            } else {
                runOne(adminId, action, bookingId, run)
            }
        }

        return BookingProcessResponse(results.count { it.success }, results.count { !it.success }, results)
    }

    private fun runOne(
        adminId: UUID,
        action: String,
        bookingId: UUID,
        run: (UUID) -> AdminValueChange,
    ): BookingProcessResult = try {
        val change = run(bookingId)
        auditLogService.adminChange(adminId, action, AuditTargetType.RESERVATION, bookingId, change.before, change.after)
        BookingProcessResult(bookingId, true, null, null)
    } catch (e: BusinessException) {
        log.info("[AdminPartnerBookingFacade] 부킹 처리 실패: action={}, bookingId={}, code={}", action, bookingId, e.result.code)
        failed(bookingId, e.result)
    } catch (e: Exception) {
        log.error("[AdminPartnerBookingFacade] 부킹 처리 중 서버 오류: action={}, bookingId={}", action, bookingId, e)
        failed(bookingId, CommonResult.ERROR)
    }

    private fun failed(bookingId: UUID, result: Result) = BookingProcessResult(bookingId, false, result.code, result.message)

    /** 요청의 items를 확인하고, 부킹과 정류장 값을 묶음으로 읽어 부킹마다 item을 채운다. 단가 기준일은 오늘(한국)이다 */
    private fun prepareConfirm(request: ConfirmPartnerBookingsRequest): PreparedConfirm {
        val requested = request.items.orEmpty()
        val requestedIds = requested.map { it.bookingId }

        if (requestedIds.toSet().size != requestedIds.size || !request.bookingIds.containsAll(requestedIds)) {
            throw BusinessException(CommonResult.VALIDATION_FAIL)
        }

        val bookings = bookingPort.findBookingsByIds(request.bookingIds).associateBy { it.bookingId }
        val agencies = bookingAgencyService.findByIds(bookings.values.map { it.agencyId }.toSet())
        val values = stopConfirmLookupPort.findConfirmValues(bookings.values.map { it.stopId }.toSet(), LocalDate.now(KST))
        val requestedById = requested.associateBy { it.bookingId }
        val items = request.bookingIds.map { id -> toItemCommand(id, bookings[id]?.let { values[it.stopId] }, requestedById[id]) }
        val refusals = bookings.values
            .mapNotNull { booking -> BookingApprovalRules.tradingAgency(agencies[booking.agencyId])?.let { booking.bookingId to it } }
            .toMap()
        val command = BookingConfirmCommand(
            bookingIds = request.bookingIds,
            contractTargetId = request.contractTargetId,
            bookingDate = request.bookingDate,
            contractStartDate = request.contractStartDate,
            contractEndDate = request.contractEndDate,
            paymentType = request.paymentType,
            items = items,
        )

        return PreparedConfirm(command, bookings, refusals)
    }

    /** 단가는 요청 값(MANUAL), 없거나 정류장 값과 금액이 같으면 정류장 값(STOP·GRADE)이다. 지역은 정류장 값, 없으면 요청 값이다 */
    private fun toItemCommand(
        bookingId: UUID,
        value: StopConfirmValueInfo?,
        requested: ConfirmPartnerBookingItem?,
    ): BookingConfirmItemCommand {
        val autoPrice = value?.unitPrice?.let(::wholeWon)
        val manualPrice = requested?.unitPrice?.takeIf { autoPrice == null || it.compareTo(autoPrice) != 0 }

        return BookingConfirmItemCommand(
            bookingId = bookingId,
            standardStopId = value?.standardStopId,
            arsNo = value?.arsNo,
            stopName = value?.stopName,
            grade = value?.grade,
            unitPrice = manualPrice ?: autoPrice,
            unitPriceSource = if (manualPrice != null) MANUAL else autoPrice?.let { value?.unitPriceSource },
            regionName = value?.regionName ?: requested?.regionName,
            notes = BookingConfirmNotesInfo(requested?.creativeNote, requested?.reportNote, requested?.replacementNote, requested?.note),
        )
    }

    /** 저장된 단가(소수 둘째 자리까지)의 뒤쪽 0을 떼어 원 단위로 넘긴다. 원 미만이 남으면 null이라 그 건은 단가 없음(R0020)이다 */
    private fun wholeWon(price: BigDecimal): BigDecimal? = price.stripTrailingZeros().takeIf { it.scale() <= 0 }?.setScale(0)

    /** reservation의 건별 실패와 iam의 거래 중지를 합친다. 한 건에 코드 하나이고 R0017 → R0006 → A0063 → 나머지 순서다 */
    private fun confirmResponse(prepared: PreparedConfirm, outcome: BookingConfirmOutcome): BookingConfirmResponse {
        val reservationFailures = (outcome as? BookingConfirmOutcome.Rejected)?.failures.orEmpty().associateBy { it.bookingId }
        val merged = prepared.command.bookingIds.distinct().mapNotNull { id ->
            val failure = reservationFailures[id]
            val refusal = prepared.refusals[id]

            when {
                failure != null && (refusal == null || failure.errorCode in AHEAD_OF_AGENCY) -> failure
                refusal != null -> BookingConfirmFailureInfo(id, prepared.bookings[id]?.stopName, refusal.code, refusal.message, emptyList())
                else -> null
            }
        }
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

    /** 겹친 계약의 계약자는 회원 이름, 회원이 없으면 계약 이름이다 */
    private fun toFailures(failures: List<BookingConfirmFailureInfo>): List<BookingConfirmFailure> {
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

    private fun groupValues(
        groupId: UUID,
        contractTargetId: UUID,
        contractStartDate: LocalDate,
        contractEndDate: LocalDate,
        paymentType: String,
    ): Map<String, String> = mapOf(
        "groupId" to groupId.toString(),
        "contractTargetId" to contractTargetId.toString(),
        "contractStartDate" to contractStartDate.toString(),
        "contractEndDate" to contractEndDate.toString(),
        "paymentType" to paymentType,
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

    private fun toAdminBooking(booking: PartnerBookingInfo, lookup: BookingLookup): AdminPartnerBooking {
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
            confirmation = booking.confirmation?.let(::toAdminConfirmation),
        )
    }

    private fun toAdminConfirmation(confirmation: BookingConfirmationInfo) = AdminBookingConfirmation(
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

    /** 확정 요청에서 채운 명령, 찾은 부킹, iam이 거절한 건(거래 중지) */
    private data class PreparedConfirm(
        val command: BookingConfirmCommand,
        val bookings: Map<UUID, PartnerBookingInfo>,
        val refusals: Map<UUID, Result>,
    )

    /** 부킹 목록을 채우는 데 쓰는 묶음 조회 결과 */
    private data class BookingLookup(
        val agencies: Map<UUID, BookingAgency>,
        val names: Map<UUID, String>,
        val stops: Map<UUID, StopInfo>,
        val managed: Map<UUID, ManagedStopInfo>,
        val regionNames: Map<UUID, String>,
    )

    private companion object {

        val KST: ZoneId = ZoneId.of("Asia/Seoul")

        const val PENDING = "PENDING"

        const val MANUAL = "MANUAL"

        val AHEAD_OF_AGENCY = setOf("R0017", "R0006")
    }
}
