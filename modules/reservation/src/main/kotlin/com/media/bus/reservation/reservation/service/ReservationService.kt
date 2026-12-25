package com.media.bus.reservation.reservation.service

import com.media.bus.common.exceptions.BusinessException
import com.media.bus.common.persistence.SQLSTATE_UNIQUE_VIOLATION
import com.media.bus.common.persistence.flushTranslating
import com.media.bus.common.time.seoulNow
import com.media.bus.common.web.wrapper.PageResult
import com.media.bus.common.web.wrapper.PageWindow
import com.media.bus.reservation.contract.dto.request.CreateContractRequest
import com.media.bus.reservation.contract.service.ContractService
import com.media.bus.reservation.reservation.dto.request.AdminReservationSearchCondition
import com.media.bus.reservation.reservation.dto.request.CompleteToContractRequest
import com.media.bus.reservation.reservation.dto.request.CreateStopReservationRequest
import com.media.bus.reservation.reservation.dto.response.MyReservationResponse
import com.media.bus.reservation.reservation.dto.response.ReservationDetailResponse
import com.media.bus.reservation.reservation.dto.response.StopInfo
import com.media.bus.reservation.reservation.entity.ReservationConsultationEntity
import com.media.bus.reservation.reservation.entity.ReservationEntity
import com.media.bus.reservation.reservation.entity.enums.BookingChannel
import com.media.bus.reservation.reservation.entity.enums.ReservationStatus
import com.media.bus.reservation.reservation.hold.HoldProperties
import com.media.bus.reservation.reservation.repository.ReservationConsultationRepository
import com.media.bus.reservation.reservation.repository.ReservationRepository
import com.media.bus.reservation.reservation.result.ReservationResult
import com.media.bus.reservation.slot.BookingLockKey
import com.media.bus.reservation.slot.BookingLockRepository
import com.media.bus.reservation.slot.HoldRevivalLimit
import com.media.bus.reservation.slot.SlotRef
import com.media.bus.reservation.slot.StopSlot
import com.media.bus.reservation.support.ValueChange
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.OffsetDateTime
import java.util.*

/** 예약 도메인의 DB 저장/조회를 담당하는 서비스 */
@Service
class ReservationService(
    private val reservationRepository: ReservationRepository,
    private val consultationRepository: ReservationConsultationRepository,
    private val contractService: ContractService,
    private val holdProperties: HoldProperties,
    private val bookingLockRepository: BookingLockRepository,
) {

    private val log = LoggerFactory.getLogger(javaClass)

    /** 예약 + 초기 상담(PENDING) row 를 생성하고 광고면을 선점한다. */
    @Transactional
    fun createReservation(
        memberId: UUID,
        stopInfo: StopInfo,
        request: CreateStopReservationRequest,
        slotNo: Short = StopSlot.DEFAULT_NO,
    ): ReservationEntity {
        val now = seoulNow()

        if (!reservationRepository.tryLockMember(memberId)) {
            throw BusinessException(ReservationResult.RESERVATION_IN_PROGRESS)
        }

        if (reservationRepository.countHoldingByMember(memberId, now) >= holdProperties.maxActivePerMember) {
            throw BusinessException(ReservationResult.RESERVATION_LIMIT_EXCEEDED)
        }

        bookingLockRepository.lock(BookingLockKey.slot(stopInfo.id, slotNo))

        if (contractService.isSlotOccupiedOn(stopInfo.id, slotNo, request.desiredContractStartDate)) {
            throw BusinessException(ReservationResult.STOP_UNDER_CONTRACT)
        }

        reservationRepository.findHolderForUpdate(stopInfo.id, slotNo)?.let { HoldExpiry.clearIfExpired(it, now) }?.let { holder ->
            throw BusinessException(
                if (holder.memberId == memberId) ReservationResult.RESERVATION_ALREADY_EXISTS
                else ReservationResult.STOP_ALREADY_HELD,
            )
        }

        val reservation = ReservationEntity.create(
            memberId = memberId,
            stopId = stopInfo.id,
            slotNo = slotNo,
            consultationRequestedAt = request.consultationRequestedAt,
            desiredContractStartDate = request.desiredContractStartDate,
            holdExpiresAt = now.plus(holdProperties.duration),
            stopName = stopInfo.stopName,
            arsNo = stopInfo.arsNo,
        )
        ReservationConsultationEntity.create(reservation, ReservationStatus.PENDING)

        flushTranslating(SQLSTATE_UNIQUE_VIOLATION) {
            BusinessException(ReservationResult.STOP_ALREADY_HELD)
        }

        log.info(
            "[ReservationService] 예약 저장 완료: reservationId={}, memberId={}, stopId={}, holdExpiresAt={}",
            reservation.id.value,
            memberId,
            stopInfo.id,
            reservation.holdExpiresAt,
        )

        return reservation
    }

    /** 본인 예약 목록 조회 (페이지네이션). */
    @Transactional(readOnly = true)
    fun getMyReservations(memberId: UUID, window: PageWindow): PageResult<MyReservationResponse> =
        PageResult(
            items = reservationRepository.findByMemberIdPaged(memberId, window).map { MyReservationResponse.of(it) },
            totalCnt = reservationRepository.countByMemberId(memberId),
            pageRows = window.size,
            pageNum = window.page,
        )

    /** 본인 예약 단건 상세 조회. */
    @Transactional(readOnly = true)
    fun getReservationDetail(memberId: UUID, reservationId: UUID): ReservationDetailResponse {
        val reservation = reservationRepository.findById(reservationId)
            ?: throw BusinessException(ReservationResult.RESERVATION_NOT_FOUND)

        if (reservation.memberId != memberId) {
            throw BusinessException(ReservationResult.RESERVATION_ACCESS_DENIED)
        }

        return ReservationDetailResponse.of(reservation, consultationRepository.findAllByReservation(reservation))
    }

    /** 예약 취소 (soft). */
    @Transactional
    fun cancelReservation(memberId: UUID, reservationId: UUID): SlotRef {
        val reservation = reservationRepository.findByIdAndMemberIdForUpdate(reservationId, memberId)
            ?: throw BusinessException(ReservationResult.RESERVATION_NOT_FOUND)

        if (!reservation.status.canTransitionTo(ReservationStatus.CANCELLED)) {
            throw BusinessException(ReservationResult.RESERVATION_NOT_CANCELLABLE)
        }

        transition(reservation, ReservationStatus.CANCELLED, note = null, now = seoulNow())
        log.info(
            "[ReservationService] 예약 취소 처리: reservationId={}, memberId={}, stopId={}",
            reservation.id.value,
            memberId,
            reservation.stopId,
        )

        return reservation.slot
    }

    /** 어드민용 전체 예약 목록 검색 및 조건부 필터링 페이징 조회. */
    @Transactional(readOnly = true)
    fun searchAdminReservations(condition: AdminReservationSearchCondition, window: PageWindow): PageResult<ReservationEntity> =
        PageResult(
            items = reservationRepository.searchAdminReservations(condition, window),
            totalCnt = reservationRepository.countAdminReservations(condition),
            pageRows = window.size,
            pageNum = window.page,
        )

    /** 예약 담당 어드민 배정/변경 */
    @Transactional
    fun assignReservation(reservationId: UUID, assigneeId: UUID): ValueChange {
        val reservation = findMemberReservationForUpdate(reservationId)

        val previousAssigneeId = reservation.assigneeId
        reservation.assignTo(assigneeId)
        log.info(
            "[ReservationService] 예약 담당자 배정 완료: reservationId={}, fromAssigneeId={}, toAssigneeId={}",
            reservationId,
            previousAssigneeId,
            assigneeId,
        )

        return ValueChange(
            before = mapOf("assigneeId" to previousAssigneeId?.toString()),
            after = mapOf("assigneeId" to assigneeId.toString()),
        )
    }

    /** 예약 상태 변경 및 상담 이력(메모) 기록. 만료는 정리 작업이, 완료는 계약 전환([completeToContract])이 맡으므로 R0006으로 거절한다. 만료된 선점을 계속 잡는 상태로 바꾸면 회원 한도를 다시 본다 */
    @Transactional
    fun updateReservationStatus(
        reservationId: UUID,
        targetStatus: ReservationStatus,
        note: String?,
    ): ReservationChange {
        val lockedMemberId = if (targetStatus.holdsSlot) lockMemberOfExpiredHold(reservationId) else null
        val reservation = findMemberReservationForUpdate(reservationId)
        val now = seoulNow()
        val fromStatus = reservation.status

        if (targetStatus in NOT_CHANGED_BY_ADMIN || !fromStatus.canTransitionTo(targetStatus)) {
            throw BusinessException(ReservationResult.RESERVATION_INVALID_STATE_TRANSITION)
        }

        if (targetStatus.holdsSlot) checkRevivalLimit(reservation, now, lockedMemberId)

        transition(reservation, targetStatus, note, now)
        log.info(
            "[ReservationService] 예약 상태 변경 완료: reservationId={}, fromStatus={}, toStatus={}",
            reservationId,
            fromStatus,
            targetStatus,
        )

        return ReservationChange(
            values = ValueChange(
                before = mapOf("status" to fromStatus.name),
                after = mapOf("status" to targetStatus.name),
            ),
            released = reservation.slot.takeUnless { targetStatus.holdsSlot },
        )
    }

    /** 예약을 완료(COMPLETED) 처리하고 같은 트랜잭션에서 계약을 생성한다. 정류장을 먼저 잠그고 예약 행을 잠근다. */
    @Transactional
    fun completeToContract(
        reservationId: UUID,
        stopInfo: StopInfo,
        request: CompleteToContractRequest,
        slotNo: Short = StopSlot.DEFAULT_NO,
    ): ReservationChange {
        bookingLockRepository.lock(BookingLockKey.slot(stopInfo.id, slotNo))
        val reservation = findMemberReservationForUpdate(reservationId)

        if (!reservation.status.canTransitionTo(ReservationStatus.COMPLETED)) {
            throw BusinessException(ReservationResult.RESERVATION_INVALID_STATE_TRANSITION)
        }

        val fromStatus = reservation.status
        transition(reservation, ReservationStatus.COMPLETED, request.note, seoulNow())
        reservation.flush()

        val contractRequest = CreateContractRequest(
            stopId = reservation.stopId,
            contractName = request.contractName,
            totalAmount = request.totalAmount,
            payAmount = request.payAmount,
            paymentCycle = request.paymentCycle,
            paymentMethod = request.paymentMethod,
            memberId = reservation.memberId,
            note = request.note,
            managerId = reservation.assigneeId,
            contractStartDate = request.contractStartDate,
            contractEndDate = request.contractEndDate,
        )
        val contract = contractService.createContract(stopInfo, contractRequest, reservation.slotNo)

        log.info(
            "[ReservationService] 예약 완료 및 계약 생성: reservationId={}, contractId={}, memberId={}, stopId={}",
            reservationId,
            contract.id.value,
            reservation.memberId,
            stopInfo.id,
        )

        return ReservationChange(
            values = ValueChange(
                before = mapOf("status" to fromStatus.name),
                after = mapOf("status" to reservation.status.name, "contractId" to contract.id.value.toString()),
            ),
            released = reservation.slot,
        )
    }

    /** 회원 예약이 만료 시각이 지난 선점이면 그 회원. 아니면 null이다. 되살리기 전에 회원 잠금 행을 준비할 때 쓴다 */
    @Transactional(readOnly = true)
    fun findMemberOfExpiredHold(reservationId: UUID): UUID? = reservationRepository.findMemberOfExpiredHold(reservationId, seoulNow())

    /** 선점 만료 일시를 바꾼다(관리자 연장). 이미 만료된 선점이면 회원 한도를 다시 본다 */
    @Transactional
    fun extendHold(reservationId: UUID, holdExpiresAt: OffsetDateTime): ValueChange {
        if (!holdExpiresAt.isAfter(seoulNow())) {
            throw BusinessException(ReservationResult.RESERVATION_HOLD_INVALID_EXPIRY)
        }

        val lockedMemberId = lockMemberOfExpiredHold(reservationId)
        val reservation = findMemberReservationForUpdate(reservationId)
        val now = seoulNow()

        if (!reservation.status.holdsSlot) {
            throw BusinessException(ReservationResult.RESERVATION_HOLD_NOT_EXTENDABLE)
        }

        checkRevivalLimit(reservation, now, lockedMemberId)

        val previousExpiresAt = reservation.holdExpiresAt
        reservation.extendHold(holdExpiresAt, now)
        log.info(
            "[ReservationService] 선점 기간 연장: reservationId={}, fromExpiresAt={}, toExpiresAt={}",
            reservationId,
            previousExpiresAt,
            holdExpiresAt,
        )

        return ValueChange(
            before = mapOf("holdExpiresAt" to previousExpiresAt?.toString()),
            after = mapOf("holdExpiresAt" to holdExpiresAt.toString()),
        )
    }

    /** 선점 기간이 지난 예약을 `EXPIRED` 로 종료한다. */
    @Transactional
    fun expireOverdueHolds(): List<SlotRef> {
        val now = seoulNow()
        val overdue = reservationRepository.findExpiredHoldsForUpdate(now, holdProperties.expiryBatchSize)
        overdue.forEach { HoldExpiry.expire(it, now) }

        if (overdue.isNotEmpty()) {
            log.info("[ReservationService] 선점 만료 처리: count={}, reservationIds={}", overdue.size, overdue.map { it.id.value })
        }

        return overdue.map { it.slot }
    }

    /** 회원 예약 상세 조회 (어드민용). 파트너 부킹은 없는 예약으로 본다 */
    @Transactional(readOnly = true)
    fun getReservationDetailForAdmin(reservationId: UUID): ReservationDetailResponse {
        val reservation = reservationRepository.findById(reservationId)?.takeIf { it.channel == BookingChannel.MEMBER }
            ?: throw BusinessException(ReservationResult.RESERVATION_NOT_FOUND)

        return ReservationDetailResponse.of(reservation, consultationRepository.findAllByReservation(reservation))
    }

    /** 회원 예약이 잡은 광고면. 예약의 광고면은 바뀌지 않으므로 잠그기 전에 읽어도 된다. 파트너 부킹은 없는 예약으로 본다 */
    @Transactional(readOnly = true)
    fun getMemberReservationSlot(reservationId: UUID): SlotRef =
        reservationRepository.findById(reservationId)?.takeIf { it.channel == BookingChannel.MEMBER }?.slot
            ?: throw BusinessException(ReservationResult.RESERVATION_NOT_FOUND)

    /** 관리자 예약 기능이 바꾸는 회원 예약을 잠금 조회한다. 파트너 부킹은 없는 예약으로 본다 */
    private fun findMemberReservationForUpdate(reservationId: UUID): ReservationEntity =
        reservationRepository.findByIdForUpdate(reservationId)?.takeIf { it.channel == BookingChannel.MEMBER }
            ?: throw BusinessException(ReservationResult.RESERVATION_NOT_FOUND)

    /** 만료된 선점이면 예약 행보다 먼저 회원을 기다리지 않고 잠근다. 잠근 회원을 돌려주고, 만료되지 않았거나 잠그지 못했으면 null이다 */
    private fun lockMemberOfExpiredHold(reservationId: UUID): UUID? =
        reservationRepository.findMemberOfExpiredHold(reservationId, seoulNow())?.takeIf(reservationRepository::tryLockMember)

    private fun checkRevivalLimit(
        reservation: ReservationEntity,
        now: OffsetDateTime,
        lockedMemberId: UUID?,
    ) = HoldRevivalLimit.check(
        reservation,
        now,
        lockedMemberId,
        holdProperties.maxActivePerMember,
        reservationRepository::countHoldingByMember,
    )

    /** 상태와 이력을 함께 바꾼다. */
    private fun transition(
        reservation: ReservationEntity,
        target: ReservationStatus,
        note: String?,
        now: OffsetDateTime,
    ) {
        reservation.changeStatus(target, holdExpiresAt = now.plus(holdProperties.duration), now = now)
        ReservationConsultationEntity.create(reservation, target, note)
    }

    private companion object {

        val NOT_CHANGED_BY_ADMIN = setOf(ReservationStatus.EXPIRED, ReservationStatus.COMPLETED)
    }
}
