package com.media.bus.reservation.booking.service

import com.media.bus.common.exceptions.BusinessException
import com.media.bus.common.exceptions.ServiceException
import com.media.bus.common.result.Result
import com.media.bus.common.result.type.CommonResult
import com.media.bus.reservation.booking.dto.ConfirmBookingsCommand
import com.media.bus.reservation.booking.dto.ConfirmConflict
import com.media.bus.reservation.booking.dto.ConfirmFailure
import com.media.bus.reservation.booking.dto.ConfirmItemCommand
import com.media.bus.reservation.booking.dto.ConfirmNotes
import com.media.bus.reservation.booking.dto.ConfirmNotesChange
import com.media.bus.reservation.booking.dto.ConfirmNotesUpdate
import com.media.bus.reservation.booking.dto.ConfirmResult
import com.media.bus.reservation.booking.dto.ConfirmUpdateResult
import com.media.bus.reservation.booking.dto.UpdateConfirmCommand
import com.media.bus.reservation.booking.entity.BookingConfirmGroupEntity
import com.media.bus.reservation.booking.entity.BookingConfirmItemEntity
import com.media.bus.reservation.booking.entity.enums.BookingAction
import com.media.bus.reservation.booking.entity.enums.BookingActorType
import com.media.bus.reservation.booking.entity.enums.UnitPriceSource
import com.media.bus.reservation.booking.lock.BookingLockKey
import com.media.bus.reservation.booking.lock.BookingLockRepository
import com.media.bus.reservation.booking.repository.BookingConfirmGroupRepository
import com.media.bus.reservation.booking.repository.PartnerBookingRepository
import com.media.bus.reservation.contract.entity.ContractEntity
import com.media.bus.reservation.contract.service.ContractService
import com.media.bus.reservation.contracttarget.service.ContractTargetService
import com.media.bus.reservation.reservation.entity.ReservationEntity
import com.media.bus.reservation.reservation.entity.enums.ReservationStatus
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
    fun check(command: ConfirmBookingsCommand): ConfirmResult {
        val bookings = partnerBookingRepository.findByIds(command.bookingIds).associateBy { it.id.value }
        val failures = inspectConfirm(command, bookings)

        return if (failures.isEmpty()) ConfirmResult.Confirmed(null) else ConfirmResult.Rejected(failures)
    }

    /** 정류장 → 부킹 행 → 계약 대상(공유 잠금) 순으로 잠그고 모든 건을 다시 확인한다. 다 지나면 그룹 한 줄과 부킹마다 줄·상태·이력을 쓴다. 만료 일시는 없앤다 */
    @Transactional
    fun confirm(
        adminId: UUID,
        command: ConfirmBookingsCommand,
        slots: Collection<SlotRef>,
    ): ConfirmResult {
        val bookings = lockInOrder(command.bookingIds, slots)
        contractTargetService.requireActiveLocked(command.contractTargetId)
        val failures = inspectConfirm(command, bookings)

        if (failures.isNotEmpty()) {
            logRejected(failures)

            return ConfirmResult.Rejected(failures)
        }

        val now = now()
        val ordered = command.bookingIds.map(bookings::getValue)
        val items = command.items.associateBy { it.bookingId }
        val group = BookingConfirmGroupEntity.create(
            agencyId = agencyOf(ordered),
            contractTargetId = command.contractTargetId,
            bookingDate = command.bookingDate,
            contractStartDate = command.contractStartDate,
            contractEndDate = command.contractEndDate,
            paymentType = command.paymentType,
            confirmedBy = adminId,
            previousGroupId = null,
        )
        group.flush()
        val groupId = group.id.value

        ordered.forEach { booking ->
            createItem(groupId, booking, items.getValue(booking.id.value), adminId)
            booking.moveToConfirmGroup(groupId, now)
            PartnerBookingTransition.apply(booking, BookingAction.CONFIRMED, BookingActorType.ADMIN, adminId, now, holdExpiresAt = null)
        }

        log.info(
            "[BookingConfirmService] 가부킹 확정: groupId={}, agencyId={}, bookingIds={}, adminId={}",
            groupId,
            group.agencyId,
            command.bookingIds,
            adminId,
        )

        return ConfirmResult.Confirmed(groupId)
    }

    /** 확정과 같은 순서로 잠그고, 다 지나면 새 그룹과 새 줄을 만들어 그 부킹만 옮긴다. 앞 그룹과 앞 줄은 그대로다. 계약 대상은 바꿀 때만 공유 잠금으로 다시 본다 */
    @Transactional
    fun updateConfirm(
        adminId: UUID,
        command: UpdateConfirmCommand,
        slots: Collection<SlotRef>,
    ): ConfirmUpdateResult {
        val bookings = lockInOrder(command.bookingIds, slots)
        val currentGroupIds = bookings.values.filter { it.status == ReservationStatus.CONFIRMED }.mapNotNull { it.confirmGroupId }.toSet()
        val currentGroups = confirmGroupRepository.findGroups(currentGroupIds)

        if (currentGroups.values.any { it.contractTargetId != command.contractTargetId }) {
            contractTargetService.requireActiveLocked(command.contractTargetId)
        }

        val failures =
            inspect(command.bookingIds, bookings, BookingAction.CONFIRM_UPDATED, command.contractStartDate, command.contractEndDate)

        if (failures.isNotEmpty()) {
            logRejected(failures)

            return ConfirmUpdateResult.Rejected(failures)
        }

        val now = now()
        val ordered = command.bookingIds.map(bookings::getValue)
        val movedFrom = ordered.mapNotNull { it.confirmGroupId }.distinct()
        val currentItems = confirmGroupRepository.findCurrentItems(currentGroupsByBooking(ordered))
        val overrides = command.items.associateBy { it.bookingId }
        val group = BookingConfirmGroupEntity.create(
            agencyId = agencyOf(ordered),
            contractTargetId = command.contractTargetId,
            bookingDate = command.bookingDate,
            contractStartDate = command.contractStartDate,
            contractEndDate = command.contractEndDate,
            paymentType = command.paymentType,
            confirmedBy = adminId,
            previousGroupId = movedFrom.firstOrNull(),
        )
        group.flush()
        val groupId = group.id.value

        ordered.forEach { booking ->
            val current = currentItems[booking.id.value] ?: missingItem(booking)
            val override = overrides[booking.id.value]
            val repriced = override?.unitPrice?.takeIf { it.compareTo(current.unitPrice) != 0 }
            BookingConfirmItemEntity.create(
                groupId = groupId,
                reservationId = booking.id.value,
                standardStopId = current.standardStopId,
                arsNo = current.arsNo,
                stopName = current.stopName,
                grade = current.grade,
                unitPrice = repriced ?: current.unitPrice,
                unitPriceSource = if (repriced != null) UnitPriceSource.MANUAL else current.unitPriceSource,
                regionName = override?.regionName ?: current.regionName,
                creativeNote = current.creativeNote,
                reportNote = current.reportNote,
                replacementNote = current.replacementNote,
                note = current.note,
                updatedBy = adminId,
            )
            booking.moveToConfirmGroup(groupId, now)
            PartnerBookingTransition.apply(booking, BookingAction.CONFIRM_UPDATED, BookingActorType.ADMIN, adminId, now, booking.holdExpiresAt)
        }

        log.info(
            "[BookingConfirmService] 확정 정보 수정: groupId={}, previousGroupIds={}, bookingIds={}, adminId={}",
            groupId,
            movedFrom,
            command.bookingIds,
            adminId,
        )

        return ConfirmUpdateResult.Updated(groupId, movedFrom.mapNotNull(currentGroups::get))
    }

    /** 부킹 행을 잠근 뒤 지금 그룹의 줄에서 글자 칸 넷만 바꾸고, 고친 뒤의 확정 정보를 같은 트랜잭션에서 읽어 돌려준다. 그룹과 이력은 그대로다. 확정이 아니면 R0006 */
    @Transactional
    fun updateNotes(
        adminId: UUID,
        bookingId: UUID,
        notes: ConfirmNotes,
    ): ConfirmNotesUpdate {
        val booking = partnerBookingRepository.findByIdForUpdate(bookingId) ?: throw BusinessException(ReservationResult.BOOKING_NOT_FOUND)

        if (booking.status != ReservationStatus.CONFIRMED) throw BusinessException(ReservationResult.RESERVATION_INVALID_STATE_TRANSITION)

        val currentGroups = currentGroupsByBooking(listOf(booking))
        val item = confirmGroupRepository.findCurrentItems(currentGroups)[bookingId] ?: missingItem(booking)
        val changed = item.changeNotes(notes, adminId, now())
        item.flush()
        val confirmation = confirmGroupRepository.findConfirmations(currentGroups)[bookingId] ?: missingItem(booking)
        log.info("[BookingConfirmService] 확정 글자 칸 수정: bookingId={}, groupId={}, fields={}", bookingId, item.groupId.value, changed)

        return ConfirmNotesUpdate(ConfirmNotesChange(bookingId, item.groupId.value, changed), confirmation)
    }

    /** iam이 넘긴 값을 확정한 때의 값으로 복사해 줄을 만든다. 값이 빈 건은 확인에서 걸러져 여기 오지 않는다 */
    private fun createItem(
        groupId: UUID,
        booking: ReservationEntity,
        item: ConfirmItemCommand,
        adminId: UUID,
    ): BookingConfirmItemEntity {
        val standardStopId = item.standardStopId
        val stopName = item.stopName
        val grade = item.grade
        val unitPrice = item.unitPrice
        val unitPriceSource = item.unitPriceSource

        if (standardStopId == null || stopName == null || grade == null || unitPrice == null || unitPriceSource == null) {
            log.error("[BookingConfirmService] 확인을 지난 확정 값이 비어 있음: bookingId={}", booking.id.value)
            throw ServiceException(CommonResult.ERROR)
        }

        return BookingConfirmItemEntity.create(
            groupId = groupId,
            reservationId = booking.id.value,
            standardStopId = standardStopId,
            arsNo = item.arsNo,
            stopName = stopName,
            grade = grade,
            unitPrice = unitPrice,
            unitPriceSource = unitPriceSource,
            regionName = item.regionName,
            creativeNote = item.notes.creativeNote,
            reportNote = item.notes.reportNote,
            replacementNote = item.notes.replacementNote,
            note = item.notes.note,
            updatedBy = adminId,
        )
    }

    /** 확정의 건별 확인. 정류장 값이 없으면 R0015, 단가가 없으면 R0020을 상태 확인 뒤, 계약 겹침 앞에 본다 */
    private fun inspectConfirm(command: ConfirmBookingsCommand, bookings: Map<UUID, ReservationEntity>): List<ConfirmFailure> {
        val items = command.items.associateBy { it.bookingId }

        return inspect(command.bookingIds, bookings, BookingAction.CONFIRMED, command.contractStartDate, command.contractEndDate) { id ->
            items[id]?.let(::itemFault)
        }
    }

    private fun itemFault(item: ConfirmItemCommand): Result? = when {
        item.standardStopId == null || item.stopName == null || item.grade == null -> ReservationResult.STOP_NOT_BOOKABLE
        item.unitPrice == null || item.unitPriceSource == null -> ReservationResult.BOOKING_UNIT_PRICE_MISSING
        else -> null
    }

    private fun currentGroupsByBooking(bookings: List<ReservationEntity>): Map<UUID, UUID> =
        bookings.mapNotNull { booking -> booking.confirmGroupId?.let { booking.id.value to it } }.toMap()

    private fun missingItem(booking: ReservationEntity): Nothing {
        log.error("[BookingConfirmService] 확정인데 지금 그룹의 줄이 없음: bookingId={}, groupId={}", booking.id.value, booking.confirmGroupId)
        throw ServiceException(CommonResult.ERROR)
    }

    /** 정류장 잠금 행을 키 순서로, 부킹 행을 ID 순서로 한 줄씩 잠근다. 확정과 확정 정보 수정이 함께 쓴다. 회원 예약과 없는 부킹은 빠진다 */
    private fun lockInOrder(bookingIds: Collection<UUID>, slots: Collection<SlotRef>): Map<UUID, ReservationEntity> {
        slots.map { BookingLockKey.slot(it.stopId, it.slotNo) }.distinct().sorted().forEach(bookingLockRepository::lock)

        return bookingIds.sorted().mapNotNull(partnerBookingRepository::findByIdForUpdate).associateBy { it.id.value }
    }

    /** 건마다 코드 하나를 요청 순서로 돌려준다. 없음(R0017) → 받는 상태가 아님(R0006) → [itemFault](확정의 R0015·R0020) → 넣은 기간과 겹치는 점유 계약(R0008) 순서다 */
    private fun inspect(
        bookingIds: List<UUID>,
        bookings: Map<UUID, ReservationEntity>,
        action: BookingAction,
        startDate: LocalDate,
        endDate: LocalDate,
        itemFault: (UUID) -> Result? = { null },
    ): List<ConfirmFailure> {
        val stopIds = bookings.values.filter { it.status in action.from }.map { it.stopId }.toSet()
        val overlaps = contractService.findOccupyingOverlaps(stopIds, startOf(startDate), startOf(endDate.plusDays(1)))
            .groupBy { SlotRef(it.stopId, it.slotNo) }

        return bookingIds.mapNotNull { id ->
            val booking = bookings[id]
            val overlapped = booking?.let { overlaps[it.slot] }.orEmpty()
            val fault = itemFault(id)

            when {
                booking == null -> failure(id, null, ReservationResult.BOOKING_NOT_FOUND)
                booking.status !in action.from -> failure(id, booking.stopName, action.rejection)
                fault != null -> failure(id, booking.stopName, fault)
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
