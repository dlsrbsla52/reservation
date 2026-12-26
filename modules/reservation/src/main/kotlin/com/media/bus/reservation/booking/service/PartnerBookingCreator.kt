package com.media.bus.reservation.booking.service

import com.media.bus.common.entity.common.UuidV7
import com.media.bus.common.exceptions.BaseException
import com.media.bus.common.exceptions.BusinessException
import com.media.bus.common.result.Result
import com.media.bus.common.result.type.CommonResult
import com.media.bus.common.time.SEOUL_ZONE
import com.media.bus.common.validation.InputValidator
import com.media.bus.reservation.booking.dto.CreatePartnerBookingCommand
import com.media.bus.reservation.booking.dto.PartnerBookingBatch
import com.media.bus.reservation.booking.dto.PartnerBookingItem
import com.media.bus.reservation.reservation.dto.response.StopInfo
import com.media.bus.reservation.reservation.entity.ReservationEntity
import com.media.bus.reservation.reservation.hold.StopHoldGate
import com.media.bus.reservation.reservation.result.ReservationResult
import com.media.bus.reservation.reservation.service.StopResolutionService
import com.media.bus.reservation.reservation.service.StopsForSale
import com.media.bus.reservation.slot.BookingLockKey
import com.media.bus.reservation.slot.BookingLockPreparer
import com.media.bus.reservation.slot.StopSlot
import io.github.resilience4j.bulkhead.BulkheadFullException
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component
import java.time.Duration
import java.time.LocalDate
import java.util.*
import kotlin.random.Random

/** 파트너 신청 묶음을 정류장마다 선착순으로 저장한다. Redis 잠금과 기다림은 트랜잭션 밖에서 한다 */
@Component
class PartnerBookingCreator(
    private val stopResolutionService: StopResolutionService,
    private val partnerBookingService: PartnerBookingService,
    private val settingService: PartnerBookingSettingService,
    private val bookingLockPreparer: BookingLockPreparer,
    private val stopHoldGate: StopHoldGate,
) {

    private val log = LoggerFactory.getLogger(javaClass)

    /** 정류장마다 선착순으로 잡고 정류장별 결과를 돌려준다. 희망 시작일이 오늘보다 앞이거나 신청 칸이 틀리면 전체를 거절한다. 기본 유지 기간과 정류장은 묶음마다 한 번 읽고, 그때 DB 자리가 없으면 정류장마다 00270이다 */
    fun create(command: CreatePartnerBookingCommand): PartnerBookingBatch {
        InputValidator.validate(command)

        if (command.desiredStartDate.isBefore(LocalDate.now(SEOUL_ZONE)) || !hasValidStopMonths(command)) {
            throw BusinessException(CommonResult.VALIDATION_FAIL)
        }

        val bookingGroupId = UuidV7.generate()
        val holdDays = try {
            settingService.findDefaultHoldDays()
        } catch (e: BulkheadFullException) {
            log.warn("[PartnerBookingCreator] 동시 요청 한도 초과로 신청 묶음 실패: agencyId={}, stops={}", command.agencyId, command.stopIds.size, e)

            return PartnerBookingBatch(bookingGroupId, command.stopIds.map { failure(it, CommonResult.BULKHEAD_FULL) })
        }

        return when (val lookup = stopResolutionService.lookUpForSale(command.stopIds)) {
            is StopsForSale.Failed -> {
                log.warn(
                    "[PartnerBookingCreator] 정류장 조회 실패로 신청 묶음 실패: agencyId={}, stopIds={}, code={}",
                    command.agencyId,
                    command.stopIds,
                    lookup.result.code,
                )

                PartnerBookingBatch(bookingGroupId, command.stopIds.map { failure(it, lookup.result) })
            }

            is StopsForSale.Found -> PartnerBookingBatch(
                bookingGroupId,
                command.stopIds.map { stopId ->
                    bookOne(stopId, command.agencyId) { save(command, bookingGroupId, holdDays, stopId, lookup.stops[stopId]) }
                },
            )
        }
    }

    private fun hasValidStopMonths(command: CreatePartnerBookingCommand): Boolean =
        command.stopIds.containsAll(command.stopContractMonths.keys) && command.stopContractMonths.values.all { it in CONTRACT_MONTHS }

    /** 정류장 하나를 잡는다. 게이트를 기다리다 난 실패까지 그 정류장의 결과로 바꿔 앞뒤 정류장의 결과를 지킨다 */
    private fun bookOne(
        stopId: UUID,
        agencyId: UUID,
        save: () -> ReservationEntity,
    ): PartnerBookingItem = try {
        val booking = stopHoldGate.holding(enterGate(stopId, agencyId), save)
        PartnerBookingItem(stopId, true, booking.id.value, booking.holdExpiresAt, null, null)
    } catch (e: BaseException) {
        rejected(stopId, agencyId, e.result)
    } catch (e: BulkheadFullException) {
        log.warn("[PartnerBookingCreator] 동시 요청 한도 초과로 부킹 실패: stopId={}, agencyId={}", stopId, agencyId, e)
        failure(stopId, CommonResult.BULKHEAD_FULL)
    } catch (e: Exception) {
        log.error("[PartnerBookingCreator] 부킹 처리 중 예기치 못한 오류: stopId={}, agencyId={}", stopId, agencyId, e)
        failure(stopId, CommonResult.ERROR)
    }

    /** Redis 잠금을 잡을 때까지 짧게 다시 시도한다. 그사이 정류장이 잡혔으면 그 코드로 거절하고, 끝까지 못 잡으면 Redis 없이 DB로 들어간다 */
    private fun enterGate(stopId: UUID, agencyId: UUID): StopHoldGate.Pass {
        repeat(GATE_ATTEMPTS) { attempt ->
            stopHoldGate.tryEnter(stopId, SLOT_NO)?.let { return it }

            partnerBookingService.findHeldResult(stopId, SLOT_NO, agencyId)?.let { throw BusinessException(it) }

            if (attempt < GATE_ATTEMPTS - 1) Thread.sleep(GATE_RETRY_DELAY)
        }

        log.info("[PartnerBookingCreator] Redis 잠금을 끝까지 못 잡아 DB 잠금으로 판정: stopId={}, agencyId={}", stopId, agencyId)

        return StopHoldGate.Pass(StopHoldGate.keyOf(stopId, SLOT_NO), null)
    }

    /** 같은 회사의 다른 신청과 겹치면(R0014) Redis 잠금을 쥔 채 트랜잭션만 짧게 다시 시도한다 */
    private fun save(
        command: CreatePartnerBookingCommand,
        bookingGroupId: UUID,
        holdDays: Int?,
        stopId: UUID,
        found: StopInfo?,
    ): ReservationEntity {
        val stop = found ?: throw stopResolutionService.stopNotFound(stopId)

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
        log.info("[PartnerBookingCreator] 부킹 실패: stopId={}, agencyId={}, code={}", stopId, agencyId, result.code)

        return failure(stopId, shown)
    }

    private fun failure(stopId: UUID, result: Result) = PartnerBookingItem(stopId, false, null, null, result.code, result.message)

    private companion object {

        const val SLOT_NO: Short = StopSlot.DEFAULT_NO

        val CONTRACT_MONTHS = 1..60

        const val GATE_ATTEMPTS = 5

        val GATE_RETRY_DELAY: Duration = Duration.ofMillis(50)

        val AGENCY_WAIT_LIMIT: Duration = Duration.ofSeconds(3)

        const val AGENCY_RETRY_MIN_MILLIS = 20L

        const val AGENCY_RETRY_MAX_MILLIS = 60L

        val HIDDEN_RESULTS: Set<Result> = setOf(ReservationResult.STOP_ALREADY_HELD, ReservationResult.STOP_UNDER_CONTRACT)
    }
}
