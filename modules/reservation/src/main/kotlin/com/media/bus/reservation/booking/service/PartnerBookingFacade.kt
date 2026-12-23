package com.media.bus.reservation.booking.service

import com.media.bus.common.entity.common.UuidV7
import com.media.bus.common.exceptions.BaseException
import com.media.bus.common.exceptions.BusinessException
import com.media.bus.common.result.Result
import com.media.bus.common.result.type.CommonResult
import com.media.bus.common.validation.InputValidator
import com.media.bus.common.web.wrapper.PageResult
import com.media.bus.reservation.booking.dto.*
import com.media.bus.reservation.booking.entity.enums.BookingAction
import com.media.bus.reservation.booking.lock.BookingLockKey
import com.media.bus.reservation.booking.lock.BookingLockPreparer
import com.media.bus.reservation.booking.repository.PartnerBookingRepository
import com.media.bus.reservation.contracttarget.service.ContractTargetService
import com.media.bus.reservation.reservation.entity.ReservationEntity
import com.media.bus.reservation.reservation.entity.enums.ReservationStatus
import com.media.bus.reservation.reservation.hold.HoldProperties
import com.media.bus.reservation.reservation.hold.SlotRef
import com.media.bus.reservation.reservation.hold.StopHoldGate
import com.media.bus.reservation.reservation.result.ReservationResult
import com.media.bus.reservation.reservation.service.StopResolutionService
import com.media.bus.reservation.slot.StopSlot
import com.media.bus.reservation.support.ValueChange
import io.github.resilience4j.bulkhead.BulkheadFullException
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import java.time.Duration
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneId
import java.util.*
import kotlin.random.Random

/** 파트너 부킹 Facade. Redis 잠금, 잠금 행 준비, 기다림을 트랜잭션 밖에서 맡는다 */
@Service
class PartnerBookingFacade(
    private val stopResolutionService: StopResolutionService,
    private val partnerBookingService: PartnerBookingService,
    private val bookingConfirmService: BookingConfirmService,
    private val settingService: PartnerBookingSettingService,
    private val contractTargetService: ContractTargetService,
    private val bookingLockPreparer: BookingLockPreparer,
    private val stopHoldGate: StopHoldGate,
    private val holdProperties: HoldProperties,
) {

    private val log = LoggerFactory.getLogger(javaClass)

    /** 정류장마다 선착순으로 잡고 정류장별 결과를 돌려준다. 희망 시작일이 오늘보다 앞이거나 신청 칸이 틀리면 전체를 거절한다. 기본 유지 기간은 묶음마다 한 번 읽고, 그때 DB 자리가 없으면 정류장마다 00270이다 */
    fun create(command: CreatePartnerBookingCommand): PartnerBookingBatch {
        InputValidator.validate(command)

        if (command.desiredStartDate.isBefore(LocalDate.now(KST))) throw BusinessException(CommonResult.VALIDATION_FAIL)

        val bookingGroupId = UuidV7.generate()
        val holdDays = try {
            settingService.findDefaultHoldDays()
        } catch (_: BulkheadFullException) {
            log.warn("[PartnerBookingFacade] 동시 요청 한도 초과로 신청 묶음 실패: agencyId={}, stops={}", command.agencyId, command.stopIds.size)

            return PartnerBookingBatch(bookingGroupId, command.stopIds.map { failure(it, CommonResult.BULKHEAD_FULL) })
        }

        return PartnerBookingBatch(bookingGroupId, command.stopIds.map { bookOne(command, bookingGroupId, holdDays, it) })
    }

    /** Redis 잠금을 잡을 때까지 짧게 다시 시도한다. 그사이 정류장이 잡혔으면 그 코드로 끝내고, 끝까지 못 잡으면 Redis 없이 DB로 들어간다 */
    private fun bookOne(
        command: CreatePartnerBookingCommand,
        bookingGroupId: UUID,
        holdDays: Int?,
        stopId: UUID,
    ): PartnerBookingItem {
        val book = { save(command, bookingGroupId, holdDays, stopId) }

        repeat(GATE_ATTEMPTS) { attempt ->
            stopHoldGate.tryEnter(stopId, SLOT_NO)?.let { pass -> return holdingGate(pass, stopId, command.agencyId, book) }

            partnerBookingService.findHeldResult(stopId, SLOT_NO, command.agencyId)?.let { return rejected(stopId, command.agencyId, it) }

            if (attempt < GATE_ATTEMPTS - 1) Thread.sleep(GATE_RETRY_DELAY)
        }

        log.info("[PartnerBookingFacade] Redis 잠금을 끝까지 못 잡아 DB 잠금으로 판정: stopId={}, agencyId={}", stopId, command.agencyId)

        return holdingGate(StopHoldGate.Pass(StopHoldGate.keyOf(stopId, SLOT_NO), null), stopId, command.agencyId, book)
    }

    /** Redis 잠금을 쥔 채 [block]을 실행하고, 성공하거나 정류장이 잡혀 있으면 점유로 확정하고 그 밖에는 놓는다 */
    private fun holdingGate(
        pass: StopHoldGate.Pass,
        stopId: UUID,
        agencyId: UUID,
        block: () -> ReservationEntity,
    ): PartnerBookingItem = try {
        val booking = block()
        stopHoldGate.confirm(pass)
        PartnerBookingItem(stopId, true, booking.id.value, booking.holdExpiresAt, null, null)
    } catch (e: BaseException) {
        if (e.result in OCCUPIED_RESULTS) stopHoldGate.confirm(pass) else stopHoldGate.leave(pass)
        rejected(stopId, agencyId, e.result)
    } catch (e: BulkheadFullException) {
        stopHoldGate.leave(pass)
        log.warn("[PartnerBookingFacade] 동시 요청 한도 초과로 부킹 실패: stopId={}, agencyId={}", stopId, agencyId, e)
        failure(stopId, CommonResult.BULKHEAD_FULL)
    } catch (e: Exception) {
        stopHoldGate.leave(pass)
        log.error("[PartnerBookingFacade] 부킹 처리 중 예기치 못한 오류: stopId={}, agencyId={}", stopId, agencyId, e)
        failure(stopId, CommonResult.ERROR)
    }

    /** 같은 회사의 다른 신청과 겹치면(R0014) Redis 잠금을 쥔 채 트랜잭션만 짧게 다시 시도한다 */
    private fun save(
        command: CreatePartnerBookingCommand,
        bookingGroupId: UUID,
        holdDays: Int?,
        stopId: UUID,
    ): ReservationEntity {
        val stop = stopResolutionService.resolveStop(stopId)

        if (!stop.bookable) throw BusinessException(ReservationResult.STOP_NOT_BOOKABLE)

        bookingLockPreparer.prepare(BookingLockKey.agency(command.agencyId), BookingLockKey.slot(stopId, SLOT_NO))
        val deadline = System.nanoTime() + AGENCY_WAIT_LIMIT.toNanos()

        while (true) {
            try {
                return partnerBookingService.create(command, bookingGroupId, stop, SLOT_NO, holdDays)
            } catch (e: BusinessException) {
                if (e.result != ReservationResult.RESERVATION_IN_PROGRESS || System.nanoTime() > deadline) throw e
            }

            Thread.sleep(Random.nextLong(AGENCY_RETRY_MIN_MILLIS, AGENCY_RETRY_MAX_MILLIS))
        }
    }

    /** 서비스가 나눈 점유 코드(R0007·R0008)는 파트너에게 "이미 부킹된 정류장" 하나로 합친다 */
    private fun rejected(
        stopId: UUID,
        agencyId: UUID,
        result: Result,
    ): PartnerBookingItem {
        val shown = if (result in HIDDEN_RESULTS) ReservationResult.STOP_ALREADY_BOOKED else result
        log.info("[PartnerBookingFacade] 부킹 실패: stopId={}, agencyId={}, code={}", stopId, agencyId, result.code)

        return failure(stopId, shown)
    }

    private fun failure(stopId: UUID, result: Result) = PartnerBookingItem(stopId, false, null, null, result.code, result.message)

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

    /** 지금 잡혀 있는 정류장을 회원 예약까지 최신순으로 돌려준다 */
    fun findBoard(
        keyword: String?,
        agencyId: UUID,
        page: Int,
        size: Int,
    ): PageResult<BookingBoardRow> {
        val raw = partnerBookingService.findBoard(keyword, safePage(page), safeSize(size))
        val unnamed = raw.items.filter { it.stopName == null }.map { it.stopId }.toSet()
        val stops = stopResolutionService.resolveStops(unnamed)

        return raw.map { booking ->
            val stop = stops[booking.stopId].takeIf { booking.stopName == null }
            BookingBoardRow(
                stopId = booking.stopId,
                arsNo = booking.arsNo ?: stop?.arsNo,
                stopName = booking.stopName ?: stop?.stopName.orEmpty(),
                ours = booking.isBookedBy(agencyId),
            )
        }
    }

    /** 회사의 부킹을 최신순으로 돌려준다 */
    fun findPage(
        agencyId: UUID,
        keyword: String?,
        status: ReservationStatus?,
        page: Int,
        size: Int,
    ): PageResult<PartnerBookingView> = partnerBookingService.search(
        PartnerBookingRepository.Filter(agencyId = agencyId, status = status, keyword = keyword),
        safePage(page),
        safeSize(size),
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
            createdFrom = condition.createdFrom?.atStartOfDay(KST)?.toOffsetDateTime(),
            createdBefore = condition.createdTo?.plusDays(1)?.atStartOfDay(KST)?.toOffsetDateTime(),
            confirmGroupId = condition.confirmGroupId,
            endedBefore = LocalDate.now(KST).takeIf { condition.endedOnly },
        ),
        safePage(page),
        safeSize(size),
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

        return partnerBookingService.approve(adminId, bookingId, reason, settingService.findDefaultHoldDays())
    }

    /** 저장하지 않고 확정과 같은 확인을 한다. 잠그지 않는다. 요청 전체가 어긋나면 예외(400·R0021·R0018·R0019)이고 건별 실패는 Rejected다 */
    fun checkConfirm(command: ConfirmBookingsCommand): ConfirmResult {
        validateConfirm(command)
        bookingConfirmService.findSlotsOfOneAgency(command.bookingIds)
        contractTargetService.requireActive(command.contractTargetId)

        return bookingConfirmService.check(command)
    }

    /** 같은 회사의 가부킹 완료를 한 그룹으로 모두 확정하거나 하나도 확정하지 않는다. 확정하면 만료 일시가 없다 */
    fun confirm(adminId: UUID, command: ConfirmBookingsCommand): ConfirmResult {
        validateConfirm(command)
        val slots = bookingConfirmService.findSlotsOfOneAgency(command.bookingIds)
        contractTargetService.requireActive(command.contractTargetId)
        prepareSlotLocks(slots)

        return bookingConfirmService.confirm(adminId, command, slots)
    }

    /** 확정된 부킹만 새 그룹과 새 줄로 옮겨 기간·대상·부킹일·납부 방식과 단가·지역을 고친다. 앞 그룹과 앞 줄은 그대로 둔다 */
    fun updateConfirm(adminId: UUID, command: UpdateConfirmCommand): ConfirmUpdateResult {
        validateBookingIds(command.bookingIds)
        validatePeriod(command.contractStartDate, command.contractEndDate)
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
        if (reason.isBlank() || reason.length > MAX_REASON_LENGTH) throw BusinessException(CommonResult.VALIDATION_FAIL)

        return partnerBookingService.revertConfirm(adminId, bookingId, reason)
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

    /** [changeConfirmNotes]에서 바뀐 칸만 돌려준다 */
    fun updateConfirmNotes(
        adminId: UUID,
        bookingId: UUID,
        notes: ConfirmNotes,
    ): ConfirmNotesChange = changeConfirmNotes(adminId, bookingId, notes).change

    /** 부킹은 1~100건이고 겹치지 않는다. 종료일은 시작일 이후다. items는 bookingIds마다 하나다 */
    private fun validateConfirm(command: ConfirmBookingsCommand) {
        validateBookingIds(command.bookingIds)
        validatePeriod(command.contractStartDate, command.contractEndDate)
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

    private fun validatePeriod(startDate: LocalDate, endDate: LocalDate) {
        if (endDate.isBefore(startDate)) throw BusinessException(CommonResult.VALIDATION_FAIL)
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
        val change = partnerBookingService.decline(adminId, bookingId, action, reason)
        change.released?.let(stopHoldGate::evict)

        return change.values
    }

    /** 가부킹 신청·완료의 만료 일시를 바꾼다(앞당기기·미루기·없애기). null이면 만료 없음이고 상태는 그대로다 */
    fun changeHold(
        adminId: UUID,
        bookingId: UUID,
        holdExpiresAt: OffsetDateTime?,
    ): ValueChange = partnerBookingService.changeHold(adminId, bookingId, holdExpiresAt)

    /** 설정 행이 없으면 기본 유지 기간 없음(만료 없음)으로 돌려준다 */
    fun findSetting(): PartnerBookingSettingView = settingService.find()

    /** 기본 유지 기간을 바꾼다. null이면 만료 없음, 1~365가 아니면 400이다. 이미 있는 부킹의 만료 일시는 바뀌지 않는다 */
    fun updateSetting(adminId: UUID, defaultHoldDays: Int?): ValueChange {
        if (defaultHoldDays != null && defaultHoldDays !in HOLD_DAYS) throw BusinessException(CommonResult.VALIDATION_FAIL)

        return settingService.update(adminId, defaultHoldDays)
    }

    /** 파트너 부킹들을 한 번에 돌려준다. 없는 것과 회원 예약은 빠진다 */
    fun findByIds(bookingIds: Collection<UUID>): List<PartnerBookingView> = partnerBookingService.findByIds(bookingIds.toSet())

    private fun safePage(page: Int): Int = page.coerceAtLeast(0)

    private fun safeSize(size: Int): Int = size.coerceIn(1, MAX_PAGE_SIZE)

    private companion object {

        val KST: ZoneId = ZoneId.of("Asia/Seoul")

        const val SLOT_NO: Short = StopSlot.DEFAULT_NO

        const val MAX_PAGE_SIZE = 100

        const val MAX_CONFIRM_SIZE = 100

        const val MAX_REASON_LENGTH = 500

        val CONTRACT_MONTHS = 1..60

        val HOLD_DAYS = 1..365

        const val GATE_ATTEMPTS = 5

        val GATE_RETRY_DELAY: Duration = Duration.ofMillis(50)

        val AGENCY_WAIT_LIMIT: Duration = Duration.ofSeconds(3)

        const val AGENCY_RETRY_MIN_MILLIS = 20L

        const val AGENCY_RETRY_MAX_MILLIS = 60L

        val OCCUPIED_RESULTS: Set<Result> = setOf(ReservationResult.STOP_ALREADY_HELD, ReservationResult.RESERVATION_ALREADY_EXISTS)

        val HIDDEN_RESULTS: Set<Result> = setOf(ReservationResult.STOP_ALREADY_HELD, ReservationResult.STOP_UNDER_CONTRACT)
    }
}
