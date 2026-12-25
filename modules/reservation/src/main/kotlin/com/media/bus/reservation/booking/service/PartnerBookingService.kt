package com.media.bus.reservation.booking.service

import com.media.bus.common.exceptions.BusinessException
import com.media.bus.common.exceptions.ServiceException
import com.media.bus.common.persistence.SQLSTATE_UNIQUE_VIOLATION
import com.media.bus.common.persistence.flushTranslating
import com.media.bus.common.result.type.CommonResult
import com.media.bus.common.time.seoulNow
import com.media.bus.common.web.wrapper.PageResult
import com.media.bus.common.web.wrapper.PageWindow
import com.media.bus.reservation.booking.dto.BookingConfirmationView
import com.media.bus.reservation.booking.dto.BookingContactView
import com.media.bus.reservation.booking.dto.BookingHistoryView
import com.media.bus.reservation.booking.dto.CreatePartnerBookingCommand
import com.media.bus.reservation.booking.dto.PartnerBookingDetailView
import com.media.bus.reservation.booking.dto.PartnerBookingView
import com.media.bus.reservation.booking.dto.SlotState
import com.media.bus.reservation.booking.entity.ReservationHistoryEntity
import com.media.bus.reservation.booking.entity.enums.BookingAction
import com.media.bus.reservation.booking.entity.enums.BookingActorType
import com.media.bus.reservation.booking.repository.BookingConfirmGroupRepository
import com.media.bus.reservation.booking.repository.PartnerBookingRepository
import com.media.bus.reservation.contract.service.ContractService
import com.media.bus.reservation.reservation.dto.response.StopInfo
import com.media.bus.reservation.reservation.entity.ReservationEntity
import com.media.bus.reservation.reservation.entity.enums.BookingChannel
import com.media.bus.reservation.reservation.entity.enums.ReservationStatus
import com.media.bus.reservation.reservation.hold.HoldProperties
import com.media.bus.reservation.reservation.repository.ReservationRepository
import com.media.bus.reservation.reservation.result.ReservationResult
import com.media.bus.reservation.reservation.service.HoldExpiry
import com.media.bus.reservation.reservation.service.ReservationChange
import com.media.bus.reservation.slot.BookingLockKey
import com.media.bus.reservation.slot.BookingLockRepository
import com.media.bus.reservation.slot.HoldRevivalLimit
import com.media.bus.reservation.slot.SlotRef
import com.media.bus.reservation.support.ValueChange
import com.media.bus.reservation.support.startOfDayKst
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.LocalDate
import java.time.OffsetDateTime
import java.util.*

/** 파트너 부킹의 트랜잭션 경계. 함수는 구현하는 쪽이 정하고 테스트는 PartnerBookingFacade로만 한다 */
@Service
class PartnerBookingService(
    private val reservationRepository: ReservationRepository,
    private val partnerBookingRepository: PartnerBookingRepository,
    private val confirmGroupRepository: BookingConfirmGroupRepository,
    private val contractService: ContractService,
    private val settingService: PartnerBookingSettingService,
    private val bookingLockRepository: BookingLockRepository,
    private val holdProperties: HoldProperties,
) {

    private val log = LoggerFactory.getLogger(javaClass)

    /** 회사 → 정류장 순서로 잠그고, 잠금 안에서 한도·신청 기간과 겹치는 계약·점유자를 다시 확인한 뒤 부킹과 신청 이력을 저장한다. [holdDays]가 null이면 만료 없음 */
    @Transactional
    fun create(
        command: CreatePartnerBookingCommand,
        bookingGroupId: UUID,
        stop: StopInfo,
        slotNo: Short,
        holdDays: Int?,
    ): ReservationEntity {
        val now = seoulNow()

        if (!bookingLockRepository.tryLock(BookingLockKey.agency(command.agencyId))) {
            throw BusinessException(ReservationResult.RESERVATION_IN_PROGRESS)
        }

        if (partnerBookingRepository.countActiveByAgency(command.agencyId, now) >= holdProperties.maxActivePerAgency) {
            throw BusinessException(ReservationResult.RESERVATION_LIMIT_EXCEEDED)
        }

        bookingLockRepository.lock(BookingLockKey.slot(stop.id, slotNo))

        if (stop.id in contractedStops(listOf(stop.id), slotNo, command.desiredStartDate, command.contractMonths)) {
            throw BusinessException(ReservationResult.STOP_UNDER_CONTRACT)
        }

        reservationRepository.findHolderForUpdate(stop.id, slotNo)?.let { HoldExpiry.clearIfExpired(it, now) }?.let { holder ->
            throw BusinessException(
                if (holder.isBookedBy(command.agencyId)) ReservationResult.RESERVATION_ALREADY_EXISTS
                else ReservationResult.STOP_ALREADY_HELD,
            )
        }

        val booking = ReservationEntity.create(
            memberId = command.requesterId,
            stopId = stop.id,
            slotNo = slotNo,
            consultationRequestedAt = now,
            desiredContractStartDate = command.desiredStartDate,
            holdExpiresAt = holdDays?.let { now.plusDays(it.toLong()) },
            stopName = stop.stopName,
            arsNo = stop.arsNo,
            channel = BookingChannel.PARTNER,
            agencyId = command.agencyId,
            bookingGroupId = bookingGroupId,
            advertiserName = command.advertiserName,
            requestMemo = command.memo,
            contractMonths = command.contractMonths,
            contactName = command.contactName,
            contactPhone = command.contactPhone,
            contactEmail = command.contactEmail,
        )
        ReservationHistoryEntity.create(
            reservation = booking,
            action = BookingAction.REQUESTED,
            fromStatus = null,
            toStatus = booking.status,
            actorType = BookingActorType.PARTNER,
            actorId = command.requesterId,
            reason = null,
            holdExpiresAt = booking.holdExpiresAt,
        )

        flushTranslating(SQLSTATE_UNIQUE_VIOLATION) {
            BusinessException(ReservationResult.STOP_ALREADY_HELD)
        }

        log.info(
            "[PartnerBookingService] 부킹 저장 완료: bookingId={}, agencyId={}, stopId={}, holdExpiresAt={}",
            booking.id.value,
            command.agencyId,
            stop.id,
            booking.holdExpiresAt,
        )

        return booking
    }

    /** 정류장을 지금 잡고 있는 쪽에 맞는 코드. 우리 회사면 R0003, 남이면 R0016, 비었으면 null이다 */
    @Transactional(readOnly = true)
    fun findHeldResult(
        stopId: UUID,
        slotNo: Short,
        agencyId: UUID,
    ): ReservationResult? {
        val holder = partnerBookingRepository.findActiveHolders(listOf(stopId), slotNo, seoulNow()).firstOrNull() ?: return null

        return if (holder.isBookedBy(agencyId)) ReservationResult.RESERVATION_ALREADY_EXISTS else ReservationResult.STOP_ALREADY_BOOKED
    }

    /** 희망 시작일(개월 수가 있으면 신청 기간) 기준의 정류장 상태. 잠그지 않으므로 조금 전 상태일 수 있다 */
    @Transactional(readOnly = true)
    fun findSlotStates(
        stopIds: Collection<UUID>,
        slotNo: Short,
        startDate: LocalDate,
        agencyId: UUID,
        contractMonths: Int?,
    ): Map<UUID, SlotState> {
        val holders = partnerBookingRepository.findActiveHolders(stopIds, slotNo, seoulNow()).associateBy { it.stopId }
        val contracted = contractedStops(stopIds, slotNo, startDate, contractMonths)

        return stopIds.associateWith { stopId ->
            val holder = holders[stopId]

            when {
                holder != null && holder.isBookedBy(agencyId) -> SlotState.Ours(holder.id.value, holder.status, holder.holdExpiresAt)

                holder != null || stopId in contracted -> SlotState.Booked

                else -> SlotState.Available
            }
        }
    }

    /** 현황판. 정류장 이름은 Facade가 채운다 */
    @Transactional(readOnly = true)
    fun findBoard(keyword: String?, window: PageWindow): PageResult<ReservationEntity> {
        val now = seoulNow()

        return PageResult(
            items = partnerBookingRepository.findBoard(keyword, now, window),
            totalCnt = partnerBookingRepository.countBoard(keyword, now),
            pageRows = window.size,
            pageNum = window.page,
        )
    }

    /** 파트너 부킹 목록. 마지막 승인·반려·가부킹 취소·확정 되돌리기의 사유와 확정의 확정 정보를 붙인다 */
    @Transactional(readOnly = true)
    fun search(filter: PartnerBookingRepository.Filter, window: PageWindow): PageResult<PartnerBookingView> = PageResult(
        items = toViews(partnerBookingRepository.search(filter, window)),
        totalCnt = partnerBookingRepository.count(filter),
        pageRows = window.size,
        pageNum = window.page,
    )

    @Transactional(readOnly = true)
    fun findByIds(bookingIds: Collection<UUID>): List<PartnerBookingView> = toViews(partnerBookingRepository.findByIds(bookingIds))

    /** 부킹 상세. [agencyId]가 있으면 그 회사의 부킹만 찾는다 */
    @Transactional(readOnly = true)
    fun findDetail(bookingId: UUID, agencyId: UUID?): PartnerBookingDetailView {
        val booking = partnerBookingRepository.findById(bookingId)?.takeIf { agencyId == null || it.agencyId == agencyId }
            ?: throw BusinessException(ReservationResult.BOOKING_NOT_FOUND)
        val history = partnerBookingRepository.findHistory(bookingId).map {
            BookingHistoryView(
                action = it.action,
                fromStatus = it.fromStatus,
                toStatus = it.toStatus,
                reason = it.reason,
                holdExpiresAt = it.holdExpiresAt,
                actorType = it.actorType,
                actorId = it.actorId,
                createdAt = it.createdAt,
            )
        }

        return PartnerBookingDetailView(toViews(listOf(booking)).single(), history)
    }

    @Transactional(readOnly = true)
    fun countActive(agencyId: UUID): Long = partnerBookingRepository.countActiveByAgency(agencyId, seoulNow())

    /** 그 직원이 저장한 가장 최근 부킹의 담당자. 같은 회사의 다른 직원 것은 보지 않는다 */
    @Transactional(readOnly = true)
    fun findLastContact(agencyId: UUID, requesterId: UUID): BookingContactView? {
        val booking = partnerBookingRepository.findLatestWithContact(agencyId, requesterId) ?: return null

        return BookingContactView(
            contactName = booking.contactName ?: return null,
            contactPhone = booking.contactPhone ?: return null,
            contactEmail = booking.contactEmail ?: return null,
        )
    }

    /** 파트너 부킹이 만료 시각이 지난 선점이면 그 거래처. 아니면 null이다. 되살리기 전에 거래처 잠금 행을 준비할 때 쓴다 */
    @Transactional(readOnly = true)
    fun findAgencyOfExpiredHold(bookingId: UUID): UUID? = partnerBookingRepository.findAgencyOfExpiredHold(bookingId, seoulNow())

    /** 가부킹 신청 한 건을 승인한다. 신청 때의 만료는 버리고 부킹 행을 잠근 뒤 읽은 기본 유지 기간으로 다시 정한다(없으면 만료 없음). 이미 만료된 신청이면 거래처 한도를 다시 본다. 계약은 보지 않는다 */
    @Transactional
    fun approve(
        adminId: UUID,
        bookingId: UUID,
        reason: String?,
    ): ValueChange {
        val lockedAgencyId = lockAgencyOfExpiredHold(bookingId)
        val booking = lockBooking(bookingId)
        val holdDays = settingService.findDefaultHoldDays()
        val now = seoulNow()
        val before = statusValues(booking)

        PartnerBookingTransition.apply(
            booking,
            BookingAction.APPROVED,
            BookingActorType.ADMIN,
            adminId,
            now,
            holdExpiresAt = holdDays?.let { now.plusDays(it.toLong()) },
            reason = reason,
        ) { checkRevivalLimit(booking, now, lockedAgencyId) }
        log.info("[PartnerBookingService] 가부킹 승인: bookingId={}, adminId={}, holdExpiresAt={}", bookingId, adminId, booking.holdExpiresAt)

        return ValueChange(before, statusValues(booking))
    }

    /** 확정을 가부킹 완료로 되돌린다. 만료는 없음이고 정류장은 그대로 잡고 있다. 지금 그룹 칸은 남는다 */
    @Transactional
    fun revertConfirm(
        adminId: UUID,
        bookingId: UUID,
        reason: String,
    ): ValueChange {
        val booking = lockBooking(bookingId)
        val before = statusValues(booking)

        PartnerBookingTransition.apply(
            booking,
            BookingAction.CONFIRM_REVERTED,
            BookingActorType.ADMIN,
            adminId,
            seoulNow(),
            holdExpiresAt = null,
            reason = reason,
        )
        log.info("[PartnerBookingService] 확정 되돌리기: bookingId={}, groupId={}, adminId={}", bookingId, booking.confirmGroupId, adminId)

        return ValueChange(before, statusValues(booking))
    }

    /** 가부킹 신청을 반려하거나(REJECTED) 가부킹을 취소한다(APPROVAL_CANCELLED). 풀린 정류장을 돌려준다 */
    @Transactional
    fun decline(
        adminId: UUID,
        bookingId: UUID,
        action: BookingAction,
        reason: String,
    ): ReservationChange {
        val booking = lockBooking(bookingId)
        val before = statusValues(booking)

        PartnerBookingTransition.apply(
            booking,
            action,
            BookingActorType.ADMIN,
            adminId,
            seoulNow(),
            holdExpiresAt = booking.holdExpiresAt,
            reason = reason,
        )
        log.info("[PartnerBookingService] 부킹 {}: bookingId={}, adminId={}", action.displayName, bookingId, adminId)

        return ReservationChange(ValueChange(before, statusValues(booking)), booking.slot)
    }

    /** 가부킹 신청·완료의 만료 일시를 바꾼다. 상태는 그대로다. null이면 만료 없음, 지금보다 뒤가 아니면 R0011이다. 이미 만료된 부킹이면 거래처 한도를 다시 본다 */
    @Transactional
    fun changeHold(
        adminId: UUID,
        bookingId: UUID,
        holdExpiresAt: OffsetDateTime?,
    ): ValueChange {
        val lockedAgencyId = lockAgencyOfExpiredHold(bookingId)
        val booking = lockBooking(bookingId)
        val now = seoulNow()
        val previous = booking.holdExpiresAt

        PartnerBookingTransition.apply(booking, BookingAction.HOLD_CHANGED, BookingActorType.ADMIN, adminId, now, holdExpiresAt) {
            if (holdExpiresAt != null && !holdExpiresAt.isAfter(now)) {
                throw BusinessException(ReservationResult.RESERVATION_HOLD_INVALID_EXPIRY)
            }

            checkRevivalLimit(booking, now, lockedAgencyId)
        }

        log.info("[PartnerBookingService] 부킹 기한 변경: bookingId={}, from={}, to={}", bookingId, previous, holdExpiresAt)

        return ValueChange(
            before = mapOf(HOLD_EXPIRES_AT to previous?.toString()),
            after = mapOf(HOLD_EXPIRES_AT to booking.holdExpiresAt?.toString()),
        )
    }

    /** 회사의 승인 전 부킹을 취소한다. 다른 회사 것은 R0017이다. 풀린 정류장을 돌려준다 */
    @Transactional
    fun cancel(
        agencyId: UUID,
        requesterId: UUID,
        bookingId: UUID,
    ): SlotRef {
        val booking = lockBooking(bookingId).takeIf { it.agencyId == agencyId }
            ?: throw BusinessException(ReservationResult.BOOKING_NOT_FOUND)

        PartnerBookingTransition.apply(
            booking,
            BookingAction.CANCELLED,
            BookingActorType.PARTNER,
            requesterId,
            seoulNow(),
            booking.holdExpiresAt,
        )
        log.info("[PartnerBookingService] 부킹 취소: bookingId={}, agencyId={}, requesterId={}", bookingId, agencyId, requesterId)

        return booking.slot
    }

    private fun lockBooking(bookingId: UUID): ReservationEntity =
        partnerBookingRepository.findByIdForUpdate(bookingId) ?: throw BusinessException(ReservationResult.BOOKING_NOT_FOUND)

    /** 만료된 선점이면 부킹 행보다 먼저 거래처를 기다리지 않고 잠근다. 잠근 거래처를 돌려주고, 만료되지 않았거나 잠그지 못했으면 null이다 */
    private fun lockAgencyOfExpiredHold(bookingId: UUID): UUID? =
        partnerBookingRepository.findAgencyOfExpiredHold(bookingId, seoulNow())
            ?.takeIf { bookingLockRepository.tryLock(BookingLockKey.agency(it)) }

    private fun checkRevivalLimit(
        booking: ReservationEntity,
        now: OffsetDateTime,
        lockedAgencyId: UUID?,
    ) = HoldRevivalLimit.check(
        booking,
        now,
        lockedAgencyId,
        holdProperties.maxActivePerAgency,
        partnerBookingRepository::countActiveByAgency,
    )

    /** 계약 때문에 잡을 수 없는 정류장. 신청과 정류장 상태가 같이 쓴다. 개월 수가 있으면 [시작일 0시, 시작일.plusMonths(개월 수) 0시)(한국)와 겹치는 점유 계약, 없으면 시작일 0시보다 뒤에 끝나는 점유 계약 */
    private fun contractedStops(
        stopIds: Collection<UUID>,
        slotNo: Short,
        startDate: LocalDate,
        contractMonths: Int?,
    ): Set<UUID> = if (contractMonths == null) {
        contractService.findStopsContractedAfter(stopIds, slotNo, startDate.startOfDayKst())
    } else {
        contractService.findStopsContractedDuring(
            stopIds,
            slotNo,
            startDate.startOfDayKst(),
            startDate.plusMonths(contractMonths.toLong()).startOfDayKst(),
        )
    }

    private fun statusValues(booking: ReservationEntity): Map<String, String?> = mapOf(
        "status" to booking.status.name,
        HOLD_EXPIRES_AT to booking.holdExpiresAt?.toString(),
    )

    /** 처리 사유와 확정 정보를 한 번에 읽어 붙인다. 확정 정보는 확정일 때만 준다 */
    private fun toViews(bookings: List<ReservationEntity>): List<PartnerBookingView> {
        val reasons = partnerBookingRepository.findDecisionReasons(bookings.map { it.id.value })
        val confirmed = bookings.filter { it.status == ReservationStatus.CONFIRMED }
            .mapNotNull { booking -> booking.confirmGroupId?.let { booking.id.value to it } }
            .toMap()
        val confirmations = confirmGroupRepository.findConfirmations(confirmed)

        return bookings.map { booking -> toView(booking, reasons[booking.id.value], confirmations[booking.id.value]) }
    }

    private fun toView(
        booking: ReservationEntity,
        decisionReason: String?,
        confirmation: BookingConfirmationView?,
    ): PartnerBookingView {
        val agencyId = booking.agencyId
        val bookingGroupId = booking.bookingGroupId

        if (agencyId == null || bookingGroupId == null) {
            log.error("[PartnerBookingService] 회사나 묶음 번호가 없는 파트너 부킹: bookingId={}", booking.id.value)
            throw ServiceException(CommonResult.ERROR)
        }

        return PartnerBookingView(
            bookingId = booking.id.value,
            bookingGroupId = bookingGroupId,
            agencyId = agencyId,
            requesterId = booking.memberId,
            stopId = booking.stopId,
            arsNo = booking.arsNo,
            stopName = booking.stopName.orEmpty(),
            status = booking.status,
            desiredStartDate = booking.desiredContractStartDate,
            contractMonths = booking.contractMonths,
            advertiserName = booking.advertiserName.orEmpty(),
            contactName = booking.contactName,
            contactPhone = booking.contactPhone,
            contactEmail = booking.contactEmail,
            memo = booking.requestMemo,
            createdAt = booking.createdAt,
            holdExpiresAt = booking.holdExpiresAt,
            decisionReason = decisionReason,
            confirmation = confirmation,
        )
    }

    private companion object {

        const val HOLD_EXPIRES_AT = "holdExpiresAt"
    }
}
