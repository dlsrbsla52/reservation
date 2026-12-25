package com.media.bus.iam.partner.facade

import com.media.bus.common.exceptions.BusinessException
import com.media.bus.common.result.Result
import com.media.bus.common.result.type.CommonResult
import com.media.bus.common.web.wrapper.PageResult
import com.media.bus.iam.audit.AuditAction
import com.media.bus.iam.audit.AuditTargetType
import com.media.bus.iam.audit.service.AuditLogService
import com.media.bus.iam.partner.dto.AdminBookingConfirmation
import com.media.bus.iam.partner.dto.AdminPartnerBooking
import com.media.bus.iam.partner.dto.AdminPartnerBookingDetail
import com.media.bus.iam.partner.dto.BookingProcessResponse
import com.media.bus.iam.partner.dto.BookingProcessResult
import com.media.bus.iam.partner.dto.ChangePartnerBookingHoldRequest
import com.media.bus.iam.partner.dto.PartnerBookingSetting
import com.media.bus.iam.partner.dto.UpdatePartnerBookingConfirmNotesRequest
import com.media.bus.iam.partner.dto.UpdatePartnerBookingSettingRequest
import com.media.bus.iam.partner.service.BookingAgencyService
import com.media.bus.iam.port.BookingStopLookupPort
import com.media.bus.iam.port.PartnerBookingAdminPort
import com.media.bus.iam.port.dto.booking.BookingConfirmNotesInfo
import com.media.bus.iam.port.dto.booking.PartnerBookingSearch
import com.media.bus.iam.port.dto.reservation.AdminValueChange
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import java.util.*

/** 부킹 관리 Facade. 목록·상세와 설정을 맡고, 승인·반려·가부킹 취소·되돌리기·기한 변경·글자 칸 수정을 한 건씩 처리한다. 묶음 확정은 [AdminBookingConfirmFacade]가 맡는다 */
@Service
class AdminPartnerBookingFacade(
    private val bookingPort: PartnerBookingAdminPort,
    private val bookingStopLookupPort: BookingStopLookupPort,
    private val bookingAgencyService: BookingAgencyService,
    private val viewAssembler: AdminBookingViewAssembler,
    private val auditLogService: AuditLogService,
) {

    private val log = LoggerFactory.getLogger(javaClass)

    fun search(
        condition: PartnerBookingSearch,
        page: Int,
        size: Int,
    ): PageResult<AdminPartnerBooking> = viewAssembler.toPage(bookingPort.search(condition, page, size))

    fun findBooking(bookingId: UUID): AdminPartnerBookingDetail = viewAssembler.toDetail(bookingPort.findBooking(bookingId))

    /** 건마다 거래 중지(A0063)·등급(R0015)을 보고 승인한다. 성공한 건마다 감사 로그를 남긴다 */
    fun approve(
        adminId: UUID,
        bookingIds: List<UUID>,
        reason: String?,
    ): BookingProcessResponse {
        val bookings = bookingPort.findBookingsByIds(bookingIds).associateBy { it.bookingId }
        val agencies = bookingAgencyService.findByIds(bookings.values.map { it.agencyId }.toSet())
        val stops = bookingStopLookupPort.getManagedStopInfos(bookings.values.map { it.stopId }.toSet())
        val refusal = { bookingId: UUID ->
            bookings[bookingId]
                ?.takeIf { it.status == PENDING }
                ?.let { BookingApprovalRules.firstFailure(agencies[it.agencyId], stops[it.stopId]) }
        }

        return processEach(adminId, AuditAction.PARTNER_BOOKING_APPROVE, bookingIds, refusal) { bookingPort.approve(adminId, it, reason) }
    }

    /** 확정을 가부킹 완료로 되돌린다. 성공한 건마다 감사 로그를 남긴다 */
    fun revertConfirm(
        adminId: UUID,
        bookingIds: List<UUID>,
        reason: String,
    ): BookingProcessResponse =
        processEach(adminId, AuditAction.PARTNER_BOOKING_CONFIRM_REVERT, bookingIds) { bookingPort.revertConfirm(adminId, it, reason) }

    /** 글자 칸 넷을 바꾸고 바뀐 칸 이름만 감사 로그에 남긴다. 응답은 reservation이 고친 직후 읽은 확정 정보라, 그사이 되돌려져도 고친 값을 준다 */
    fun updateConfirmNotes(
        adminId: UUID,
        bookingId: UUID,
        request: UpdatePartnerBookingConfirmNotesRequest,
    ): AdminBookingConfirmation {
        val notes = BookingConfirmNotesInfo(
            creativeNote = request.creativeNote,
            reportNote = request.reportNote,
            replacementNote = request.replacementNote,
            note = request.note,
        )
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

        return viewAssembler.toConfirmation(change.confirmation)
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

    private companion object {

        const val PENDING = "PENDING"
    }
}
