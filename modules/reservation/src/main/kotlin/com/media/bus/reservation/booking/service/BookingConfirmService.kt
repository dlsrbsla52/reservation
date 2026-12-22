package com.media.bus.reservation.booking.service

import com.media.bus.common.exceptions.BusinessException
import com.media.bus.common.exceptions.ServiceException
import com.media.bus.common.result.Result
import com.media.bus.common.result.type.CommonResult
import com.media.bus.reservation.booking.dto.ConfirmBookingsCommand
import com.media.bus.reservation.booking.dto.ConfirmConflict
import com.media.bus.reservation.booking.dto.ConfirmFailure
import com.media.bus.reservation.booking.dto.ConfirmResult
import com.media.bus.reservation.booking.dto.ConfirmUpdateResult
import com.media.bus.reservation.booking.dto.UpdateConfirmCommand
import com.media.bus.reservation.booking.entity.enums.BookingAction
import com.media.bus.reservation.booking.lock.BookingLockKey
import com.media.bus.reservation.booking.lock.BookingLockRepository
import com.media.bus.reservation.booking.repository.BookingConfirmGroupRepository
import com.media.bus.reservation.booking.repository.PartnerBookingRepository
import com.media.bus.reservation.contract.entity.ContractEntity
import com.media.bus.reservation.contract.service.ContractService
import com.media.bus.reservation.contracttarget.service.ContractTargetService
import com.media.bus.reservation.reservation.entity.ReservationEntity
import com.media.bus.reservation.reservation.hold.SlotRef
import com.media.bus.reservation.reservation.result.ReservationResult
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneId
import java.util.*

/** 확정과 확정 정보 수정의 트랜잭션 경계. 모든 건을 쓰기 전에 확인하고, 하나라도 걸리면 아무것도 쓰지 않는다 */
@Service
class BookingConfirmService(
    private val partnerBookingRepository: PartnerBookingRepository,
    private val confirmGroupRepository: BookingConfirmGroupRepository,
    private val bookingLockRepository: BookingLockRepository,
    private val contractService: ContractService,
    private val contractTargetService: ContractTargetService,
) {

    private val log = LoggerFactory.getLogger(javaClass)

    /** 잠글 정류장을 트랜잭션 밖에서 읽는다. 회사가 둘 이상이면 R0021이다. 없는 부킹과 회원 예약은 보지 않는다 */
    @Transactional(readOnly = true)
    fun findSlotsOfOneAgency(bookingIds: Collection<UUID>): List<SlotRef> {
        val bookings = partnerBookingRepository.findByIds(bookingIds)

        if (bookings.map { it.agencyId }.distinct().size > 1) throw BusinessException(ReservationResult.BOOKING_AGENCY_MIXED)

        return bookings.map { it.slot }
    }

    /** 잠그지 않고 확정과 같은 건별 확인만 한다 */
    @Transactional(readOnly = true)
    fun check(command: ConfirmBookingsCommand): ConfirmResult = TODO()

    /** 잠금 안에서 계약 대상과 모든 건을 다시 확인하고, 다 지나면 그룹 한 줄과 부킹마다 줄·상태·이력을 쓴다. 만료 일시는 없앤다 */
    @Transactional
    fun confirm(
        adminId: UUID,
        command: ConfirmBookingsCommand,
        slots: Collection<SlotRef>,
    ): ConfirmResult = TODO()

    /** 확정과 같은 순서로 잠그고, 다 지나면 새 그룹과 새 줄을 만들어 그 부킹만 옮긴다. 앞 그룹과 앞 줄은 그대로다. 계약 대상은 바꿀 때만 다시 본다 */
    @Transactional
    fun updateConfirm(
        adminId: UUID,
        command: UpdateConfirmCommand,
        slots: Collection<SlotRef>,
    ): ConfirmUpdateResult = TODO()

    /** 정류장 잠금 행을 키 순서로, 부킹 행을 ID 순서로 한 줄씩 잠근다. 확정과 확정 정보 수정이 함께 쓴다. 회원 예약과 없는 부킹은 빠진다 */
    private fun lockInOrder(bookingIds: Collection<UUID>, slots: Collection<SlotRef>): Map<UUID, ReservationEntity> {
        slots.map { BookingLockKey.slot(it.stopId, it.slotNo) }.distinct().sorted().forEach(bookingLockRepository::lock)

        return bookingIds.sorted().mapNotNull(partnerBookingRepository::findByIdForUpdate).associateBy { it.id.value }
    }

    /** 건마다 코드 하나를 요청 순서로 돌려준다. 없음(R0017) → 받는 상태가 아님(R0006) → 넣은 기간과 겹치는 점유 계약(R0008) 순서다. 확정의 R0015·R0020은 R0006 뒤에 끼운다 */
    private fun inspect(
        bookingIds: List<UUID>,
        bookings: Map<UUID, ReservationEntity>,
        action: BookingAction,
        startDate: LocalDate,
        endDate: LocalDate,
    ): List<ConfirmFailure> {
        val stopIds = bookings.values.filter { it.status in action.from }.map { it.stopId }.toSet()
        val overlaps = contractService.findOccupyingOverlaps(stopIds, startOf(startDate), startOf(endDate.plusDays(1)))
            .groupBy { SlotRef(it.stopId, it.slotNo) }

        return bookingIds.mapNotNull { id ->
            val booking = bookings[id]
            val overlapped = booking?.let { overlaps[it.slot] }.orEmpty()

            when {
                booking == null -> failure(id, null, ReservationResult.BOOKING_NOT_FOUND)
                booking.status !in action.from -> failure(id, booking.stopName, action.rejection)
                overlapped.isNotEmpty() -> ConfirmFailure(
                    bookingId = id,
                    stopName = booking.stopName,
                    errorCode = ReservationResult.STOP_UNDER_CONTRACT.code,
                    message = PERIOD_OVERLAP_MESSAGE,
                    conflicts = overlapped.map(::toConflict),
                )

                else -> null
            }
        }
    }

    private fun failure(
        bookingId: UUID,
        stopName: String?,
        result: Result,
    ) = ConfirmFailure(bookingId, stopName, result.code, result.message, emptyList())

    /** 계약자 이름은 iam이 memberId로 채운다. 종료일은 종료 일시 1초 전의 한국 날짜다(다음 날 0시에 끝나는 계약을 하루 늦게 보이지 않게) */
    private fun toConflict(contract: ContractEntity) = ConfirmConflict(
        contractId = contract.id.value,
        memberId = contract.memberId,
        contractName = contract.contractName,
        startDate = contract.contractStartDate.atZoneSameInstant(KST).toLocalDate(),
        endDate = contract.contractEndDate.minusSeconds(1).atZoneSameInstant(KST).toLocalDate(),
    )

    private fun logRejected(failures: List<ConfirmFailure>) {
        log.info("[BookingConfirmService] 아무것도 쓰지 않음: failures={}", failures.map { it.bookingId to it.errorCode })
    }

    private fun agencyOf(bookings: List<ReservationEntity>): UUID = bookings.firstNotNullOfOrNull { it.agencyId } ?: run {
        log.error("[BookingConfirmService] 회사가 없는 파트너 부킹: bookingIds={}", bookings.map { it.id.value })
        throw ServiceException(CommonResult.ERROR)
    }

    private fun now(): OffsetDateTime = OffsetDateTime.now(KST)

    private fun startOf(date: LocalDate): OffsetDateTime = date.atStartOfDay(KST).toOffsetDateTime()

    private companion object {

        const val PERIOD_OVERLAP_MESSAGE = "넣은 기간에 이미 계약이 있습니다."

        val KST: ZoneId = ZoneId.of("Asia/Seoul")
    }
}
