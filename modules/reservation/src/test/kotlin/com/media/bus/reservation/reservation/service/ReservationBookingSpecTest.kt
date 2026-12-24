package com.media.bus.reservation.reservation.service

import com.media.bus.reservation.contract.dto.request.CreateContractRequest
import com.media.bus.reservation.contract.entity.enums.PaymentCycle
import com.media.bus.reservation.contract.entity.enums.PaymentMethod
import com.media.bus.reservation.reservation.dto.request.AdminReservationSearchCondition
import com.media.bus.reservation.reservation.dto.request.CompleteToContractRequest
import com.media.bus.reservation.reservation.entity.enums.BookingChannel
import com.media.bus.reservation.reservation.entity.enums.ReservationStatus
import com.media.bus.reservation.reservation.result.ReservationResult
import com.media.bus.reservation.slot.BookingLockKey
import com.media.bus.reservation.slot.StopSlot
import com.media.bus.reservation.support.*
import com.media.bus.reservation.support.InMemoryHoldGate.Mode
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.*
import java.math.BigDecimal
import java.time.OffsetDateTime
import java.util.*

/** 파트너 부킹이 들어온 뒤의 회원 예약, 기존 관리자 예약 기능, 직접 계약 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@Timeout(60)
@DisplayName("파트너 부킹과 함께 쓰는 회원 예약과 계약")
class ReservationBookingSpecTest {

    private val env = BookingTestEnv.h2()

    private val startDate = today().plusDays(30)

    @BeforeEach
    fun skipRedis() {
        env.redis.mode = Mode.DOWN
    }

    @AfterAll
    fun tearDown() = env.close()

    private val completeRequest = CompleteToContractRequest(
        contractName = "테스트 계약",
        totalAmount = BigDecimal("1000"),
        payAmount = null,
        paymentCycle = PaymentCycle.MONTHLY,
        paymentMethod = PaymentMethod.BANK_TRANSFER,
        contractStartDate = today().kst(),
        contractEndDate = today().plusDays(365).kst(),
        note = null,
    )

    private fun contractRequest(stopId: UUID) = CreateContractRequest(
        stopId = stopId,
        contractName = "테스트 계약",
        totalAmount = BigDecimal("1000"),
        payAmount = null,
        paymentCycle = PaymentCycle.MONTHLY,
        paymentMethod = PaymentMethod.BANK_TRANSFER,
        memberId = null,
        note = null,
        contractStartDate = today().kst(),
        contractEndDate = today().plusDays(365).kst(),
    )

    @Test
    fun `회원 예약에도 정류장 이름과 번호가 저장되고 파트너 정보는 비어 있다`() {
        val stop = env.stop()

        val saved = env.saved(env.reserved(UUID.randomUUID(), stop))

        assertThat(saved.stopName).isEqualTo(stop.stopName)
        assertThat(saved.arsNo).isEqualTo(stop.arsNo)
        assertThat(saved.channel).isEqualTo(BookingChannel.MEMBER)
        assertThat(saved.agencyId).isNull()
        assertThat(saved.bookingGroupId).isNull()
        assertThat(env.historyOf(saved.id)).isEmpty()
        assertThat(env.consultationsOf(saved.id)).containsExactly(ReservationStatus.PENDING)
    }

    @Test
    fun `등급이 없는 정류장은 회원도 R0015로 실패한다`() {
        val stop = env.stop(bookable = false)

        val item = env.reserve(UUID.randomUUID(), stop)

        assertThat(item.success).isFalse()
        assertThat(item.errorCode).isEqualTo(ReservationResult.STOP_NOT_BOOKABLE.code)
        assertThat(env.savedOn(stop)).isEmpty()
    }

    @Test
    fun `회원에게는 잡힌 정류장과 계약 중인 정류장의 코드가 지금처럼 다르다`() {
        val memberId = UUID.randomUUID()
        val held = env.stop().also { env.book(UUID.randomUUID(), it) }
        val contracted = env.stop().also { env.insertContract(it, startDate.kst(), startDate.plusDays(1).kst()) }
        val own = env.stop().also { env.reserved(memberId, it) }

        val codes = listOf(held, contracted, own).map { env.reserve(memberId, it, startDate).errorCode }

        assertThat(codes).containsExactly(
            ReservationResult.STOP_ALREADY_HELD.code,
            ReservationResult.STOP_UNDER_CONTRACT.code,
            ReservationResult.RESERVATION_ALREADY_EXISTS.code,
        )
    }

    @Test
    fun `기존 관리자 예약 목록에는 회원 예약만 나온다`() {
        val memberStop = env.stop()
        val partnerStop = env.stop()
        val reservationId = env.reserved(UUID.randomUUID(), memberStop)
        val bookingId = env.bookApproved(UUID.randomUUID(), partnerStop)
        val search = { status: ReservationStatus?, stopId: UUID? ->
            env.reservations.searchAdminReservations(AdminReservationSearchCondition(status = status, stopId = stopId), 0, 100)
        }

        val all = search(null, null)

        assertThat(all.items.map { it.reservationId }).contains(reservationId).doesNotContain(bookingId)
        assertThat(all.totalCnt).isEqualTo(all.items.size.toLong())
        assertThat(search(null, partnerStop.id).totalCnt).isZero()
        assertThat(search(ReservationStatus.APPROVED, null).totalCnt).isZero()
    }

    @Test
    fun `기존 관리자 예약 기능에 파트너 부킹 번호를 넣으면 R0001이고 아무것도 바뀌지 않는다`() {
        val bookingId = env.book(UUID.randomUUID(), env.stop())
        val calls: List<() -> Unit> = listOf(
            { env.reservations.getReservationDetailForAdmin(bookingId) },
            { env.reservations.assignReservation(bookingId, UUID.randomUUID()) },
            { env.reservations.updateReservationStatus(bookingId, ReservationStatus.CONSULTING, null) },
            { env.reservations.updateReservationStatus(bookingId, ReservationStatus.APPROVED, null) },
            { env.reservations.updateReservationStatus(bookingId, ReservationStatus.REJECTED, null) },
            { env.reservations.extendHold(bookingId, OffsetDateTime.now(KST).plusDays(20)) },
            { env.reservations.completeReservationToContract(bookingId, completeRequest) },
        )

        calls.forEach { env.assertRejectedWithoutChange(bookingId, ReservationResult.RESERVATION_NOT_FOUND, it) }

        assertThat(env.consultationsOf(bookingId)).isEmpty()
    }

    @Test
    fun `회원 예약은 관리자가 확정 상태로 바꿀 수 없다`() {
        val reservationId = env.reserved(UUID.randomUUID(), env.stop())

        env.assertRejectedWithoutChange(reservationId, ReservationResult.RESERVATION_INVALID_STATE_TRANSITION) {
            env.reservations.updateReservationStatus(reservationId, ReservationStatus.APPROVED, null)
        }
    }

    @Test
    fun `잠금 행이 없던 정류장에도 직접 계약을 등록할 수 있다`() {
        val stop = env.stop()
        assertThat(env.lockRowCount(BookingLockKey.slot(stop.id, StopSlot.DEFAULT_NO))).isZero()

        env.contracts.createContract(contractRequest(stop.id))

        assertThat(env.contractCountOn(stop)).isEqualTo(1)
    }

    @Test
    fun `잠금 행이 없던 옛 회원 예약도 계약으로 전환할 수 있다`() {
        val stop = env.stop()
        val reservationId = env.insertOldReservation(stop, ReservationStatus.CONSULTING)

        env.reservations.completeReservationToContract(reservationId, completeRequest)

        assertThat(env.saved(reservationId).status).isEqualTo(ReservationStatus.COMPLETED)
        assertThat(env.contractCountOn(stop)).isEqualTo(1)
    }
}
