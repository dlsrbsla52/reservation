package com.media.bus.reservation.reservation.service

import com.media.bus.common.exceptions.BusinessException
import com.media.bus.common.exceptions.StorageException
import com.media.bus.common.result.type.CommonResult
import com.media.bus.common.web.wrapper.PageResult
import com.media.bus.contract.security.MemberPrincipal
import com.media.bus.reservation.booking.lock.BookingLockPreparer
import com.media.bus.reservation.reservation.dto.request.CreateStopReservationRequest
import com.media.bus.reservation.reservation.dto.response.MyReservationResponse
import com.media.bus.reservation.reservation.dto.response.StopInfo
import com.media.bus.reservation.reservation.entity.ReservationEntity
import com.media.bus.reservation.reservation.entity.enums.ReservationStatus
import com.media.bus.reservation.reservation.hold.SlotRef
import com.media.bus.reservation.reservation.hold.StopHoldGate
import com.media.bus.reservation.reservation.result.ReservationResult
import com.media.bus.reservation.slot.StopSlot
import com.media.bus.reservation.support.ValueChange
import io.github.resilience4j.bulkhead.Bulkhead
import io.github.resilience4j.bulkhead.BulkheadFullException
import io.mockk.every
import io.mockk.impl.annotations.InjectMockKs
import io.mockk.impl.annotations.MockK
import io.mockk.junit5.MockKExtension
import io.mockk.mockk
import io.mockk.verify
import io.mockk.verifyOrder
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import java.time.LocalDate
import java.time.OffsetDateTime
import java.util.*

/** ReservationFacade 단위 테스트 */
@ExtendWith(MockKExtension::class)
@DisplayName("ReservationFacade 단위 테스트")
class ReservationFacadeTest {

    @MockK
    private lateinit var stopResolutionService: StopResolutionService

    @MockK
    private lateinit var reservationService: ReservationService

    @MockK(relaxUnitFun = true)
    private lateinit var stopHoldGate: StopHoldGate

    @MockK(relaxUnitFun = true)
    private lateinit var bookingLockPreparer: BookingLockPreparer

    @InjectMockKs
    private lateinit var reservationFacade: ReservationFacade

    private val memberId = UUID.randomUUID()
    private val stopId = UUID.randomUUID()
    private val slotNo = StopSlot.DEFAULT_NO
    private val principal = mockk<MemberPrincipal>().also { every { it.id } returns memberId }

    private fun stopInfo(id: UUID) = StopInfo(id = id, stopId = "STOP-001", stopName = "강남역", arsNo = "01234", bookable = true)

    private fun request(vararg stopIds: UUID) = CreateStopReservationRequest(
        stopId = linkedSetOf(*stopIds),
        consultationRequestedAt = OffsetDateTime.parse("2026-11-20T10:00:00+09:00"),
        desiredContractStartDate = LocalDate.of(2027, 1, 1),
    )

    private fun pass(id: UUID) = StopHoldGate.Pass(StopHoldGate.keyOf(id, slotNo), "token-$id")

    /** DB 저장에 성공한 예약 엔티티 대역 */
    private fun savedReservation(holdExpiresAt: OffsetDateTime): ReservationEntity {
        val reservationId = UUID.randomUUID()

        return mockk<ReservationEntity>().also {
            every { it.id.value } returns reservationId
            every { it.holdExpiresAt } returns holdExpiresAt
        }
    }

    /** stop 정보가 아직 결합되지 않은(null) 원시 예약 row */
    private fun rawReservation(): MyReservationResponse =
        MyReservationResponse(
            reservationId = UUID.randomUUID(),
            stopId = stopId,
            stopNumber = null,
            stopName = null,
            status = ReservationStatus.PENDING,
            holdExpiresAt = null,
            consultationRequestedAt = OffsetDateTime.now(),
            desiredContractStartDate = LocalDate.of(2027, 1, 1),
            createdAt = OffsetDateTime.now(),
        )

    @Test
    fun `동시 요청 한도를 넘으면 게이트를 풀고 한도 초과 코드로 실패를 돌려준다`() {
        val req = request(stopId)
        val entered = pass(stopId)
        every { stopHoldGate.tryEnter(stopId, slotNo) } returns entered
        every { stopResolutionService.resolveStop(stopId) } returns stopInfo(stopId)
        every { reservationService.createReservation(memberId, stopInfo(stopId), req, slotNo) } throws
            BulkheadFullException.createBulkheadFullException(Bulkhead.ofDefaults("dummy"))

        val item = reservationFacade.createReservation(principal, req).results.single()

        assertThat(item.success).isFalse()
        assertThat(item.errorCode).isEqualTo(CommonResult.BULKHEAD_FULL.code)
        verify { stopHoldGate.leave(entered) }
    }

    @Test
    fun `예약 성공`() {
        val req = request(stopId)
        val holdExpiresAt = OffsetDateTime.parse("2026-11-27T10:00:00+09:00")
        val saved = savedReservation(holdExpiresAt)
        every { stopHoldGate.tryEnter(stopId, slotNo) } returns pass(stopId)
        every { stopResolutionService.resolveStop(stopId) } returns stopInfo(stopId)
        every { reservationService.createReservation(memberId, stopInfo(stopId), req, slotNo) } returns saved

        val result = reservationFacade.createReservation(principal, req)

        assertThat(result.successCount).isEqualTo(1)
        assertThat(result.failureCount).isZero()
        assertThat(result.results.single().success).isTrue()
        assertThat(result.results.single().reservationId).isEqualTo(saved.id.value)
        assertThat(result.results.single().holdExpiresAt).isEqualTo(holdExpiresAt)
        verifyOrder {
            stopHoldGate.tryEnter(stopId, slotNo)
            stopResolutionService.resolveStop(stopId)
            reservationService.createReservation(memberId, stopInfo(stopId), req, slotNo)
            stopHoldGate.confirm(pass(stopId))
        }
    }

    @Test
    fun `게이트 거절`() {
        every { stopHoldGate.tryEnter(stopId, slotNo) } returns null

        val result = reservationFacade.createReservation(principal, request(stopId))

        assertThat(result.successCount).isZero()
        assertThat(result.results.single().success).isFalse()
        assertThat(result.results.single().errorCode).isEqualTo(ReservationResult.STOP_ALREADY_HELD.code)
        verify(exactly = 0) { stopResolutionService.resolveStop(any()) }
        verify(exactly = 0) { reservationService.createReservation(any(), any(), any(), any()) }
    }

    @Test
    fun `부분 성공`() {
        val first = UUID.randomUUID()
        val held = UUID.randomUUID()
        val third = UUID.randomUUID()
        val req = request(first, held, third)
        listOf(first, held, third).forEach {
            every { stopHoldGate.tryEnter(it, slotNo) } returns pass(it)
            every { stopResolutionService.resolveStop(it) } returns stopInfo(it)
        }
        every { reservationService.createReservation(memberId, stopInfo(first), req, slotNo) } returns
            savedReservation(OffsetDateTime.now())
        every { reservationService.createReservation(memberId, stopInfo(held), req, slotNo) } throws
            BusinessException(ReservationResult.STOP_ALREADY_HELD)
        every { reservationService.createReservation(memberId, stopInfo(third), req, slotNo) } returns
            savedReservation(OffsetDateTime.now())

        val result = reservationFacade.createReservation(principal, req)

        assertThat(result.successCount).isEqualTo(2)
        assertThat(result.failureCount).isEqualTo(1)
        assertThat(result.results.map { it.stopId }).containsExactly(first, held, third)
        assertThat(result.results.map { it.success }).containsExactly(true, false, true)
        assertThat(result.results[1].errorCode).isEqualTo(ReservationResult.STOP_ALREADY_HELD.code)
    }

    @Test
    fun `DB 선점 충돌 시 점유 캐시 재설정`() {
        val req = request(stopId)
        every { stopHoldGate.tryEnter(stopId, slotNo) } returns pass(stopId)
        every { stopResolutionService.resolveStop(stopId) } returns stopInfo(stopId)
        every { reservationService.createReservation(memberId, stopInfo(stopId), req, slotNo) } throws
            BusinessException(ReservationResult.STOP_ALREADY_HELD)

        reservationFacade.createReservation(principal, req)

        verify(exactly = 1) { stopHoldGate.confirm(pass(stopId)) }
        verify(exactly = 0) { stopHoldGate.leave(any()) }
    }

    @Test
    fun `정류소 없음 실패 시 게이트 해제`() {
        every { stopHoldGate.tryEnter(stopId, slotNo) } returns pass(stopId)
        every { stopResolutionService.resolveStop(stopId) } throws StorageException(ReservationResult.STOP_NOT_FOUND)

        val result = reservationFacade.createReservation(principal, request(stopId))

        assertThat(result.results.single().success).isFalse()
        assertThat(result.results.single().message).isEqualTo("요청한 정류소를 찾을 수 없습니다.")
        verify(exactly = 1) { stopHoldGate.leave(pass(stopId)) }
        verify(exactly = 0) { stopHoldGate.confirm(any()) }
    }

    @Test
    fun `예기치 못한 오류 격리`() {
        every { stopHoldGate.tryEnter(stopId, slotNo) } returns pass(stopId)
        every { stopResolutionService.resolveStop(stopId) } throws IllegalStateException("연결 끊김")

        val result = reservationFacade.createReservation(principal, request(stopId))

        assertThat(result.results.single().success).isFalse()
        verify(exactly = 1) { stopHoldGate.leave(pass(stopId)) }
    }

    @Test
    fun `취소 후 점유 캐시 삭제`() {
        val reservationId = UUID.randomUUID()
        val slot = SlotRef(stopId, slotNo)
        every { reservationService.cancelReservation(memberId, reservationId) } returns slot

        reservationFacade.cancelReservation(principal, reservationId)

        verifyOrder {
            reservationService.cancelReservation(memberId, reservationId)
            stopHoldGate.evict(slot)
        }
    }

    @Test
    fun `상담 시작은 점유 캐시 유지`() {
        val reservationId = UUID.randomUUID()
        val change = ReservationChange(ValueChange(mapOf("status" to "PENDING"), mapOf("status" to "CONSULTING")), released = null)
        every { reservationService.updateReservationStatus(reservationId, ReservationStatus.CONSULTING, null) } returns change

        val values = reservationFacade.updateReservationStatus(reservationId, ReservationStatus.CONSULTING, null)

        assertThat(values).isEqualTo(change.values)
        verify(exactly = 0) { stopHoldGate.evict(any()) }
    }

    @Test
    fun `만료 후 점유 캐시 삭제`() {
        val slots = listOf(SlotRef(UUID.randomUUID(), slotNo), SlotRef(UUID.randomUUID(), slotNo))
        every { reservationService.expireOverdueHolds() } returns slots

        val expired = reservationFacade.expireOverdueHolds()

        assertThat(expired).isEqualTo(2)
        slots.forEach { verify(exactly = 1) { stopHoldGate.evict(it) } }
    }

    @Test
    fun `정상 조회 및 정류소 결합`() {
        every { reservationService.getMyReservations(memberId, 0, 20) } returns
            PageResult(items = listOf(rawReservation()), totalCnt = 1, pageRows = 20, pageNum = 0)
        every { stopResolutionService.resolveStops(setOf(stopId)) } returns
            mapOf(stopId to StopInfo(id = stopId, stopId = "STOP-001", stopName = "강남역", arsNo = "01234", bookable = true))

        val result = reservationFacade.getMemberReservations(memberId, 0, 20)

        assertThat(result.items).hasSize(1)
        assertThat(result.items[0].stopNumber).isEqualTo("STOP-001")
        assertThat(result.items[0].stopName).isEqualTo("강남역")
        assertThat(result.totalCnt).isEqualTo(1L)
        verify { reservationService.getMyReservations(memberId, 0, 20) }
    }

    @Test
    fun `정류소 조회 실패 fallback`() {
        every { reservationService.getMyReservations(memberId, 0, 20) } returns
            PageResult(items = listOf(rawReservation()), totalCnt = 1, pageRows = 20, pageNum = 0)
        every { stopResolutionService.resolveStops(setOf(stopId)) } returns emptyMap()

        val result = reservationFacade.getMemberReservations(memberId, 0, 20)

        assertThat(result.items).hasSize(1)
        assertThat(result.items[0].stopNumber).isNull()
        assertThat(result.items[0].stopName).isNull()
    }
}
