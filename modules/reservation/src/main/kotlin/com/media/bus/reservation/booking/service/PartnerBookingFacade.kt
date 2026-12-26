package com.media.bus.reservation.booking.service

import com.media.bus.common.exceptions.BusinessException
import com.media.bus.common.result.type.CommonResult
import com.media.bus.common.time.SEOUL_ZONE
import com.media.bus.common.validation.InputValidator
import com.media.bus.common.web.wrapper.PageResult
import com.media.bus.common.web.wrapper.PageWindow
import com.media.bus.reservation.booking.dto.*
import com.media.bus.reservation.booking.entity.enums.BookingAction
import com.media.bus.reservation.booking.repository.PartnerBookingRepository
import com.media.bus.reservation.contracttarget.service.ContractTargetService
import com.media.bus.reservation.reservation.entity.enums.ReservationStatus
import com.media.bus.reservation.reservation.hold.HoldProperties
import com.media.bus.reservation.reservation.hold.StopHoldGate
import com.media.bus.reservation.reservation.service.StopResolutionService
import com.media.bus.reservation.slot.BookingLockKey
import com.media.bus.reservation.slot.BookingLockPreparer
import com.media.bus.reservation.slot.SlotRef
import com.media.bus.reservation.slot.StopSlot
import com.media.bus.reservation.support.ValueChange
import com.media.bus.reservation.support.startOfDayKst
import org.springframework.stereotype.Service
import java.time.LocalDate
import java.time.OffsetDateTime
import java.util.*

/** 파트너 부킹 Facade. Redis 잠금, 잠금 행 준비, 기다림을 트랜잭션 밖에서 맡는다 */
@Service
class PartnerBookingFacade(
    private val partnerBookingCreator: PartnerBookingCreator,
    private val stopResolutionService: StopResolutionService,
    private val partnerBookingService: PartnerBookingService,
    private val bookingBoardService: BookingBoardService,
    private val bookingConfirmService: BookingConfirmService,
    private val settingService: PartnerBookingSettingService,
    private val contractTargetService: ContractTargetService,
    private val bookingLockPreparer: BookingLockPreparer,
    private val stopHoldGate: StopHoldGate,
    private val holdProperties: HoldProperties,
) {

    /** 정류장마다 선착순으로 잡고 정류장별 결과를 돌려준다. 희망 시작일이 오늘보다 앞이거나 신청 칸이 틀리면 전체를 거절한다. 기본 유지 기간과 정류장은 묶음마다 한 번 읽고, 그때 DB 자리가 없으면 정류장마다 00270이다 */
    fun create(command: CreatePartnerBookingCommand): PartnerBookingBatch = partnerBookingCreator.create(command)

    /** 정류장마다 상태를 돌려준다. 요청한 정류장은 모두 맵에 있다. 개월 수가 있으면 신청과 같은 기간 [시작일, 시작일 + 개월 수)로 계약을 보고, 1~60이 아니면 400이다 */
    fun findSlotStates(
        stopIds: Collection<UUID>,
        startDate: LocalDate,
        agencyId: UUID,
        contractMonths: Int? = null,
    ): Map<UUID, SlotState> {
        if (contractMonths != null && contractMonths !in CONTRACT_MONTHS) throw BusinessException(CommonResult.VALIDATION_FAIL)

        if (stopIds.isEmpty()) return emptyMap()

        return partnerBookingService.findSlotStates(stopIds.toSet(), SLOT_NO, startDate, agencyId, contractMonths)
    }

    /** 지금 잡혀 있는 정류장을 회원 예약과 아직 끝나지 않은 계약까지 최신순으로 돌려준다 */
    fun findBoard(
        keyword: String?,
        agencyId: UUID,
        page: Int,
        size: Int,
    ): PageResult<BookingBoardRow> {
        val word = keyword?.trim()?.takeIf { it.isNotEmpty() }
        val lines = bookingBoardService.findBoard(word, word?.let(::findContractedStopIds), agencyId, PageWindow.of(page, size))
        val stops = stopResolutionService.resolveStops(lines.items.filter { it.stopName == null }.map { it.stopId }.toSet())

        return lines.map { it.toRow(stops[it.stopId]) }
    }

    /** 계약에는 정류장 이름이 없어, 계약 중인 정류장의 이름과 번호를 읽어 부킹 검색과 같은 조건으로 고른다 */
    private fun findContractedStopIds(word: String): Set<UUID> =
        bookingBoardService.findContractedStopIds()
            .chunked(STOP_LOOKUP_SIZE)
            .flatMap { stopResolutionService.resolveStops(it).values }
            .filter { word in it.stopName || it.arsNo == word }
            .map { it.id }
            .toSet()

    /** 회사의 부킹을 최신순으로 돌려준다 */
    fun findPage(
        agencyId: UUID,
        keyword: String?,
        status: ReservationStatus?,
        page: Int,
        size: Int,
    ): PageResult<PartnerBookingView> = partnerBookingService.search(
        PartnerBookingRepository.Filter(agencyId = agencyId, status = status, keyword = keyword),
        PageWindow.of(page, size),
    )

    /** 다른 회사의 부킹이거나 없으면 R0017로 거절한다 */
    fun findDetail(agencyId: UUID, bookingId: UUID): PartnerBookingDetailView = partnerBookingService.findDetail(bookingId, agencyId)

    /** 직원이 마지막 신청에 쓴 담당자. 신청한 적이 없거나 담당자가 없으면 null이다. 같은 회사의 다른 직원 것은 보지 않는다 */
    fun findLastContact(agencyId: UUID, requesterId: UUID): BookingContactView? = partnerBookingService.findLastContact(agencyId, requesterId)

    /** 회사의 승인 전 부킹을 취소한다 */
    fun cancel(
        agencyId: UUID,
        requesterId: UUID,
        bookingId: UUID,
    ) {
        stopHoldGate.evict(partnerBookingService.cancel(agencyId, requesterId, bookingId))
    }

    /** 만료 시각이 지난 부킹은 쓰는 수에 넣지 않고 만료 없는 부킹은 넣는다 */
    fun findQuota(agencyId: UUID): BookingQuota = BookingQuota(holdProperties.maxActivePerAgency, partnerBookingService.countActive(agencyId))

    /** 모든 회사의 부킹을 최신순으로 돌려준다 */
    fun searchForAdmin(
        condition: PartnerBookingSearchCondition,
        page: Int,
        size: Int,
    ): PageResult<PartnerBookingView> = partnerBookingService.search(
        PartnerBookingRepository.Filter(
            agencyId = condition.agencyId,
            status = condition.status,
            bookingGroupId = condition.bookingGroupId,
            keyword = condition.keyword,
            createdFrom = condition.createdFrom?.startOfDayKst(),
            createdBefore = condition.createdTo?.plusDays(1)?.startOfDayKst(),
            confirmGroupId = condition.confirmGroupId,
            endedBefore = LocalDate.now(SEOUL_ZONE).takeIf { condition.endedOnly },
        ),
        PageWindow.of(page, size),
    )

    /** 회원 예약이거나 없으면 R0017로 거절한다 */
    fun findDetailForAdmin(bookingId: UUID): PartnerBookingDetailView = partnerBookingService.findDetail(bookingId, null)

    /** 가부킹 신청 한 건을 승인한다. 사유는 비워도 되고 500자까지다. 만료 일시는 그때 설정으로 다시 정한다. 가부킹 신청이 아니면 R0006 */
    fun approve(
        adminId: UUID,
        bookingId: UUID,
        reason: String?,
    ): ValueChange {
        if (reason != null && reason.length > MAX_REASON_LENGTH) throw BusinessException(CommonResult.VALIDATION_FAIL)

        prepareRevivalLock(bookingId)

        return partnerBookingService.approve(adminId, bookingId, reason)
    }

    /** 만료된 선점이면 서비스가 잠글 거래처 잠금 행을 본 트랜잭션 전에 만들어 둔다. 옛 부킹에는 이 행이 없다 */
    private fun prepareRevivalLock(bookingId: UUID) {
        partnerBookingService.findAgencyOfExpiredHold(bookingId)?.let { bookingLockPreparer.prepare(BookingLockKey.agency(it)) }
    }

    /** 저장하지 않고 확정과 같은 확인을 한다. 잠그지 않는다. 요청 전체가 어긋나면 예외(400·R0021·R0018·R0019)이고 건별 실패는 Rejected다 */
    fun checkConfirm(command: ConfirmBookingsCommand): ConfirmResult {
        validateConfirm(command)
        bookingConfirmService.findSlotsOfOneAgency(command.bookingIds)
        contractTargetService.requireActive(command.terms.contractTargetId)

        return bookingConfirmService.check(command)
    }

    /** 같은 회사의 가부킹 완료를 한 그룹으로 모두 확정하거나 하나도 확정하지 않는다. 확정하면 만료 일시가 없다 */
    fun confirm(adminId: UUID, command: ConfirmBookingsCommand): ConfirmResult {
        validateConfirm(command)
        val slots = bookingConfirmService.findSlotsOfOneAgency(command.bookingIds)
        contractTargetService.requireActive(command.terms.contractTargetId)
        prepareSlotLocks(slots)

        return bookingConfirmService.confirm(adminId, command, slots)
    }

    /** 확정된 부킹만 새 그룹과 새 줄로 옮겨 기간·대상·부킹일·납부 방식과 단가·지역을 고친다. 앞 그룹과 앞 줄은 그대로 둔다 */
    fun updateConfirm(adminId: UUID, command: UpdateConfirmCommand): ConfirmUpdateResult {
        validateBookingIds(command.bookingIds)
        validatePeriod(command.terms)
        validateOverrides(command)
        val slots = bookingConfirmService.findSlotsOfOneAgency(command.bookingIds)
        prepareSlotLocks(slots)

        return bookingConfirmService.updateConfirm(adminId, command, slots)
    }

    /** 확정을 가부킹 완료로 되돌린다. 정류장은 풀지 않고 만료 일시는 없다. 사유는 필수이고 500자까지다. 확정이 아니면 R0006 */
    fun revertConfirm(
        adminId: UUID,
        bookingId: UUID,
        reason: String,
    ): ValueChange {
        validateReason(reason)

        return partnerBookingService.revertConfirm(adminId, bookingId, reason)
    }

    /** 되돌리기·반려·가부킹 취소의 사유는 필수이고 500자까지다 */
    private fun validateReason(reason: String) {
        if (reason.isBlank() || reason.length > MAX_REASON_LENGTH) throw BusinessException(CommonResult.VALIDATION_FAIL)
    }

    /** 확정 줄의 글자 칸 넷을 보낸 값으로 바꾸고(null이면 비운다) 고친 뒤의 확정 정보를 함께 돌려준다. 이력은 남기지 않는다. 확정이 아니면 R0006, 각 500자를 넘으면 400 */
    fun changeConfirmNotes(
        adminId: UUID,
        bookingId: UUID,
        notes: ConfirmNotes,
    ): ConfirmNotesUpdate {
        InputValidator.validate(notes)

        return bookingConfirmService.updateNotes(adminId, bookingId, notes)
    }

    /** 부킹은 1~100건이고 겹치지 않는다. 종료일은 시작일 이후다. items는 bookingIds마다 하나다 */
    private fun validateConfirm(command: ConfirmBookingsCommand) {
        validateBookingIds(command.bookingIds)
        validatePeriod(command.terms)
        validateItems(command)
    }

    /** items가 bookingIds와 같은 부킹을 한 번씩 담는지, 글자 칸과 지역 이름의 길이, 단가가 0보다 큰지 본다 */
    private fun validateItems(command: ConfirmBookingsCommand) {
        val itemIds = command.items.map { it.bookingId }

        if (itemIds.size != command.bookingIds.size || itemIds.toSet() != command.bookingIds.toSet()) {
            throw BusinessException(CommonResult.VALIDATION_FAIL)
        }

        command.items.forEach(InputValidator::validate)
    }

    /** items의 부킹이 bookingIds 안에 있고 겹치지 않는지, 단가와 지역 이름이 맞는지 본다 */
    private fun validateOverrides(command: UpdateConfirmCommand) {
        val itemIds = command.items.map { it.bookingId }

        if (itemIds.toSet().size != itemIds.size || !command.bookingIds.containsAll(itemIds)) {
            throw BusinessException(CommonResult.VALIDATION_FAIL)
        }

        command.items.forEach(InputValidator::validate)
    }

    private fun validateBookingIds(bookingIds: List<UUID>) {
        if (bookingIds.size !in 1..MAX_CONFIRM_SIZE || bookingIds.toSet().size != bookingIds.size) {
            throw BusinessException(CommonResult.VALIDATION_FAIL)
        }
    }

    private fun validatePeriod(terms: ConfirmTerms) {
        if (terms.contractEndDate.isBefore(terms.contractStartDate)) throw BusinessException(CommonResult.VALIDATION_FAIL)
    }

    /** 정류장 잠금 행을 본 트랜잭션 전에 만들어 둔다 */
    private fun prepareSlotLocks(slots: Collection<SlotRef>) {
        bookingLockPreparer.prepare(*slots.map { BookingLockKey.slot(it.stopId, it.slotNo) }.distinct().toTypedArray())
    }

    /** 가부킹 신청을 반려한다 */
    fun reject(
        adminId: UUID,
        bookingId: UUID,
        reason: String,
    ): ValueChange = decline(adminId, bookingId, BookingAction.REJECTED, reason)

    /** 가부킹 완료를 취소한다(가부킹 취소). 상태는 REJECTED가 된다 */
    fun cancelApproval(
        adminId: UUID,
        bookingId: UUID,
        reason: String,
    ): ValueChange = decline(adminId, bookingId, BookingAction.APPROVAL_CANCELLED, reason)

    /** 저장이 끝난 뒤 풀린 정류장의 점유 캐시를 지운다 */
    private fun decline(
        adminId: UUID,
        bookingId: UUID,
        action: BookingAction,
        reason: String,
    ): ValueChange {
        validateReason(reason)
        val change = partnerBookingService.decline(adminId, bookingId, action, reason)
        change.released?.let(stopHoldGate::evict)

        return change.values
    }

    /** 가부킹 신청·완료의 만료 일시를 바꾼다(앞당기기·미루기·없애기). null이면 만료 없음이고 상태는 그대로다 */
    fun changeHold(
        adminId: UUID,
        bookingId: UUID,
        holdExpiresAt: OffsetDateTime?,
    ): ValueChange {
        prepareRevivalLock(bookingId)

        return partnerBookingService.changeHold(adminId, bookingId, holdExpiresAt)
    }

    /** 설정 행이 없으면 기본 유지 기간 없음(만료 없음)으로 돌려준다 */
    fun findSetting(): PartnerBookingSettingView = settingService.find()

    /** 기본 유지 기간을 바꾼다. null이면 만료 없음, 1~365가 아니면 400이다. 이미 있는 부킹의 만료 일시는 바뀌지 않는다 */
    fun updateSetting(adminId: UUID, defaultHoldDays: Int?): ValueChange {
        if (defaultHoldDays != null && defaultHoldDays !in HOLD_DAYS) throw BusinessException(CommonResult.VALIDATION_FAIL)

        return settingService.update(adminId, defaultHoldDays)
    }

    /** 파트너 부킹들을 한 번에 돌려준다. 없는 것과 회원 예약은 빠진다 */
    fun findByIds(bookingIds: Collection<UUID>): List<PartnerBookingView> = partnerBookingService.findByIds(bookingIds.toSet())

    private companion object {

        const val SLOT_NO: Short = StopSlot.DEFAULT_NO

        const val MAX_CONFIRM_SIZE = 100

        const val MAX_REASON_LENGTH = 500

        const val STOP_LOOKUP_SIZE = 200

        val CONTRACT_MONTHS = 1..60

        val HOLD_DAYS = 1..365
    }
}
