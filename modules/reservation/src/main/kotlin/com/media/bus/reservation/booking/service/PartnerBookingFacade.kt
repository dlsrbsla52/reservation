package com.media.bus.reservation.booking.service

import com.media.bus.common.entity.common.UuidV7
import com.media.bus.common.exceptions.BaseException
import com.media.bus.common.exceptions.BusinessException
import com.media.bus.common.result.Result
import com.media.bus.common.result.type.CommonResult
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
    private val bookingApprovalService: BookingApprovalService,
    private val settingService: PartnerBookingSettingService,
    private val contractTargetService: ContractTargetService,
    private val bookingLockPreparer: BookingLockPreparer,
    private val stopHoldGate: StopHoldGate,
    private val holdProperties: HoldProperties,
) {

    private val log = LoggerFactory.getLogger(javaClass)

    /** 정류장마다 선착순으로 잡고 정류장별 결과를 돌려준다. 희망 시작일이 오늘보다 앞이면 전체를 거절한다. 기본 유지 기간은 묶음마다 한 번 읽는다 */
    fun create(command: CreatePartnerBookingCommand): PartnerBookingBatch {
        if (command.desiredStartDate.isBefore(LocalDate.now(KST))) throw BusinessException(CommonResult.VALIDATION_FAIL)

        val bookingGroupId = UuidV7.generate()
        val holdDays = settingService.findDefaultHoldDays()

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

    /** 정류장마다 상태를 돌려준다. 요청한 정류장은 모두 맵에 있다 */
    fun findSlotStates(
        stopIds: Collection<UUID>,
        startDate: LocalDate,
        agencyId: UUID,
    ): Map<UUID, SlotState> {
        if (stopIds.isEmpty()) return emptyMap()

        return partnerBookingService.findSlotStates(stopIds.toSet(), SLOT_NO, startDate, agencyId)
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
            approvalGroupId = condition.approvalGroupId,
            endedBefore = LocalDate.now(KST).takeIf { condition.endedOnly },
        ),
        safePage(page),
        safeSize(size),
    )

    /** 회원 예약이거나 없으면 R0017로 거절한다 */
    fun findDetailForAdmin(bookingId: UUID): PartnerBookingDetailView = partnerBookingService.findDetail(bookingId, null)

    /** 저장하지 않고 승인과 같은 확인을 한다. 잠그지 않는다. 요청 전체가 어긋나면 예외(400·R0021·R0018·R0019)이고 건별 실패는 Rejected다 */
    fun checkApproval(command: ApproveBookingsCommand): ApprovalResult {
        validateApproval(command)
        bookingApprovalService.findSlotsOfOneAgency(command.bookingIds)
        contractTargetService.requireActive(command.contractTargetId)

        return bookingApprovalService.check(command)
    }

    /** 같은 회사의 가부킹 신청을 한 그룹으로 모두 승인하거나 하나도 승인하지 않는다. 만료 일시는 그때 설정으로 다시 정한다 */
    fun approve(adminId: UUID, command: ApproveBookingsCommand): ApprovalResult {
        validateApproval(command)
        val slots = bookingApprovalService.findSlotsOfOneAgency(command.bookingIds)
        contractTargetService.requireActive(command.contractTargetId)
        prepareSlotLocks(slots)

        return bookingApprovalService.approve(adminId, command, slots)
    }

    /** 가부킹 완료된 부킹만 새 그룹으로 옮겨 기간과 계약 대상을 고친다. 앞 그룹과 만료 일시는 그대로 둔다 */
    fun updateApproval(adminId: UUID, command: UpdateApprovalCommand): ApprovalUpdateResult {
        validateBookingIds(command.bookingIds)
        validatePeriod(command.contractStartDate, command.contractEndDate)
        val slots = bookingApprovalService.findSlotsOfOneAgency(command.bookingIds)
        prepareSlotLocks(slots)

        return bookingApprovalService.updateApproval(adminId, command, slots)
    }

    /** 부킹은 1~100건이고 겹치지 않는다. 시작일은 오늘(한국) 이후, 종료일은 시작일 이후다 */
    private fun validateApproval(command: ApproveBookingsCommand) {
        validateBookingIds(command.bookingIds)
        validatePeriod(command.contractStartDate, command.contractEndDate)

        if (command.contractStartDate.isBefore(LocalDate.now(KST)) || (command.reason?.length ?: 0) > MAX_REASON_LENGTH) {
            throw BusinessException(CommonResult.VALIDATION_FAIL)
        }
    }

    private fun validateBookingIds(bookingIds: List<UUID>) {
        if (bookingIds.size !in 1..MAX_APPROVAL_SIZE || bookingIds.toSet().size != bookingIds.size) {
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

    /** 승인 전 부킹을 반려한다 */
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

        const val MAX_APPROVAL_SIZE = 100

        const val MAX_REASON_LENGTH = 500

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
