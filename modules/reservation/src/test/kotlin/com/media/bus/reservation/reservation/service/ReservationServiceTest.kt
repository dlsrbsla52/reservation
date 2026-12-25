package com.media.bus.reservation.reservation.service

import com.media.bus.common.exceptions.BusinessException
import com.media.bus.common.result.Result
import com.media.bus.reservation.contract.service.ContractService
import com.media.bus.reservation.reservation.dto.request.CreateStopReservationRequest
import com.media.bus.reservation.reservation.dto.response.StopInfo
import com.media.bus.reservation.reservation.entity.ReservationConsultationEntity
import com.media.bus.reservation.reservation.entity.ReservationConsultationTable
import com.media.bus.reservation.reservation.entity.ReservationEntity
import com.media.bus.reservation.reservation.entity.ReservationTable
import com.media.bus.reservation.reservation.entity.enums.ReservationStatus
import com.media.bus.reservation.reservation.hold.HoldProperties
import com.media.bus.reservation.reservation.repository.ReservationConsultationRepository
import com.media.bus.reservation.reservation.repository.ReservationRepository
import com.media.bus.reservation.reservation.result.ReservationResult
import com.media.bus.reservation.slot.BookingLockRepository
import com.media.bus.reservation.slot.SlotRef
import com.media.bus.reservation.slot.StopSlot
import io.mockk.every
import io.mockk.mockk
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.SchemaUtils
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import java.time.Duration
import java.time.LocalDate
import java.time.OffsetDateTime
import java.util.*

/** 예약 저장 규칙 테스트. 잠금·선점 조회는 PostgreSQL 전용이라 저장소를 목으로 두고, 엔티티 변경은 H2에 실제로 쓴다 */
@DisplayName("ReservationService")
class ReservationServiceTest {

    private val db: Database = Database.connect(
        url = "jdbc:h2:mem:reservation_${UUID.randomUUID().toString().take(8)};MODE=PostgreSQL;DB_CLOSE_DELAY=-1",
        driver = "org.h2.Driver",
    )

    private val reservationRepository = mockk<ReservationRepository>()
    private val contractService = mockk<ContractService>()
    private val holdProperties = HoldProperties(duration = Duration.ofDays(7), maxActivePerMember = 2, expiryBatchSize = 10)
    private val service = ReservationService(
        reservationRepository,
        ReservationConsultationRepository(),
        contractService,
        holdProperties,
        mockk<BookingLockRepository>(relaxUnitFun = true),
    )

    private val memberId: UUID = UUID.randomUUID()
    private val stop = StopInfo(id = UUID.randomUUID(), stopId = "100000012", stopName = "테스트정류소", arsNo = "01234", bookable = true)
    private val request = CreateStopReservationRequest(
        stopId = setOf(stop.id),
        consultationRequestedAt = OffsetDateTime.parse("2026-12-20T10:00:00+09:00"),
        desiredContractStartDate = LocalDate.of(2027, 1, 1),
    )

    init {
        transaction(db) {
            exec("CREATE SCHEMA IF NOT EXISTS reservation")
            SchemaUtils.create(ReservationTable, ReservationConsultationTable)
        }
    }

    private fun <T> tx(block: () -> T): T = transaction(db) { block() }

    private fun assertRejected(expected: Result, block: () -> Unit) {
        assertThatThrownBy { tx(block) }
            .isInstanceOf(BusinessException::class.java)
            .extracting("result")
            .isEqualTo(expected)
    }

    /** 상태와 선점 만료 일시를 정해 예약을 저장한다 */
    private fun saveReservation(
        owner: UUID = memberId,
        status: ReservationStatus = ReservationStatus.PENDING,
        holdExpiresAt: OffsetDateTime = OffsetDateTime.now().plusDays(1),
    ): UUID = tx {
        val reservation = ReservationEntity.create(
            memberId = owner,
            stopId = stop.id,
            slotNo = StopSlot.DEFAULT_NO,
            consultationRequestedAt = request.consultationRequestedAt,
            desiredContractStartDate = request.desiredContractStartDate,
            holdExpiresAt = holdExpiresAt,
        )

        if (status != ReservationStatus.PENDING) {
            reservation.changeStatus(status, holdExpiresAt, OffsetDateTime.now())
        }

        reservation.id.value
    }

    private fun histories(reservationId: UUID): List<Pair<ReservationStatus, String?>> = tx {
        ReservationConsultationEntity.find { ReservationConsultationTable.reservationId eq reservationId }.map { it.status to it.note }
    }

    private fun stubCreatable(holding: Long = 0, occupied: Boolean = false) {
        every { reservationRepository.tryLockMember(memberId) } returns true
        every { reservationRepository.countHoldingByMember(memberId, any()) } returns holding
        every { contractService.isSlotOccupiedOn(stop.id, StopSlot.DEFAULT_NO, request.desiredContractStartDate) } returns occupied
    }

    private fun stubHolder(reservationId: UUID?) {
        every { reservationRepository.findHolderForUpdate(stop.id, StopSlot.DEFAULT_NO) } answers {
            reservationId?.let { ReservationEntity.findById(it) }
        }
    }

    /** 만료되지 않은 예약의 조회 */
    private fun stubFindForUpdate(reservationId: UUID) {
        every { reservationRepository.findMemberOfExpiredHold(reservationId, any()) } returns null
        every { reservationRepository.findByIdForUpdate(reservationId) } answers { ReservationEntity.findById(reservationId) }
    }

    @Test
    fun `선점한 사람이 없으면 PENDING 예약과 상담 이력을 만들고 선점 기간을 건다`() {
        stubCreatable()
        stubHolder(null)
        val before = OffsetDateTime.now()

        val created = tx {
            service.createReservation(memberId, stop, request).let { Triple(it.id.value, it.status, it.holdExpiresAt) }
        }

        assertThat(created.second).isEqualTo(ReservationStatus.PENDING)
        assertThat(created.third).isBetween(before.plusDays(7), OffsetDateTime.now().plusDays(7))
        assertThat(histories(created.first)).containsExactly(ReservationStatus.PENDING to null)
    }

    @Test
    fun `같은 회원의 예약이 진행 중이면 RESERVATION_IN_PROGRESS 로 거절한다`() {
        every { reservationRepository.tryLockMember(memberId) } returns false

        assertRejected(ReservationResult.RESERVATION_IN_PROGRESS) { service.createReservation(memberId, stop, request) }
    }

    @Test
    fun `회원의 선점 수가 한도에 닿으면 RESERVATION_LIMIT_EXCEEDED 로 거절한다`() {
        stubCreatable(holding = 2)

        assertRejected(ReservationResult.RESERVATION_LIMIT_EXCEEDED) { service.createReservation(memberId, stop, request) }
    }

    @Test
    fun `희망 시작일에 계약이 있는 광고면은 STOP_UNDER_CONTRACT 로 거절한다`() {
        stubCreatable(occupied = true)

        assertRejected(ReservationResult.STOP_UNDER_CONTRACT) { service.createReservation(memberId, stop, request) }
    }

    @Test
    fun `본인이 이미 선점한 광고면은 RESERVATION_ALREADY_EXISTS 로 거절한다`() {
        stubCreatable()
        stubHolder(saveReservation(owner = memberId))

        assertRejected(ReservationResult.RESERVATION_ALREADY_EXISTS) { service.createReservation(memberId, stop, request) }
    }

    @Test
    fun `다른 회원이 선점한 광고면은 STOP_ALREADY_HELD 로 거절한다`() {
        stubCreatable()
        stubHolder(saveReservation(owner = UUID.randomUUID()))

        assertRejected(ReservationResult.STOP_ALREADY_HELD) { service.createReservation(memberId, stop, request) }
    }

    @Test
    fun `선점 기간이 지난 예약은 EXPIRED 로 끝내고 새 예약을 받는다`() {
        stubCreatable()
        val overdueId = saveReservation(owner = UUID.randomUUID(), holdExpiresAt = OffsetDateTime.now().minusMinutes(1))
        stubHolder(overdueId)

        val createdId = tx { service.createReservation(memberId, stop, request).id.value }

        val overdue = tx { ReservationEntity.findById(overdueId)?.let { it.status to it.holdExpiresAt } }
        assertThat(overdue).isEqualTo(ReservationStatus.EXPIRED to null)
        assertThat(histories(overdueId)).containsExactly(ReservationStatus.EXPIRED to "선점 기간 만료")
        assertThat(createdId).isNotEqualTo(overdueId)
    }

    @Test
    fun `선점 만료 일시가 지금보다 뒤가 아니면 RESERVATION_HOLD_INVALID_EXPIRY 로 거절한다`() {
        assertRejected(ReservationResult.RESERVATION_HOLD_INVALID_EXPIRY) {
            service.extendHold(UUID.randomUUID(), OffsetDateTime.now().minusSeconds(1))
        }
    }

    @Test
    fun `없는 예약의 선점 연장은 RESERVATION_NOT_FOUND 로 거절한다`() {
        val unknownId = UUID.randomUUID()
        every { reservationRepository.findMemberOfExpiredHold(unknownId, any()) } returns null
        every { reservationRepository.findByIdForUpdate(unknownId) } returns null

        assertRejected(ReservationResult.RESERVATION_NOT_FOUND) { service.extendHold(unknownId, OffsetDateTime.now().plusDays(1)) }
    }

    @Test
    fun `선점이 끝난 예약은 RESERVATION_HOLD_NOT_EXTENDABLE 로 거절한다`() {
        val reservationId = saveReservation(status = ReservationStatus.CANCELLED)
        stubFindForUpdate(reservationId)

        assertRejected(ReservationResult.RESERVATION_HOLD_NOT_EXTENDABLE) {
            service.extendHold(reservationId, OffsetDateTime.now().plusDays(1))
        }
    }

    @Test
    fun `선점 연장은 만료 일시를 바꾸고 이전 값과 새 값을 돌려준다`() {
        val previous = OffsetDateTime.parse("2099-01-01T00:00:00+09:00")
        val next = OffsetDateTime.parse("2099-02-01T00:00:00+09:00")
        val reservationId = saveReservation(holdExpiresAt = previous)
        stubFindForUpdate(reservationId)

        val change = tx { service.extendHold(reservationId, next) }

        assertThat(OffsetDateTime.parse(change.before["holdExpiresAt"])).isEqualTo(previous)
        assertThat(change.after).isEqualTo(mapOf("holdExpiresAt" to next.toString()))
        assertThat(tx { ReservationEntity.findById(reservationId)?.holdExpiresAt }).isEqualTo(next)
    }

    @Test
    fun `기간이 지난 선점을 EXPIRED 로 끝내고 풀린 광고면을 돌려준다`() {
        val overdueId = saveReservation(holdExpiresAt = OffsetDateTime.now().minusHours(1))
        every { reservationRepository.findExpiredHoldsForUpdate(any(), 10) } answers { listOfNotNull(ReservationEntity.findById(overdueId)) }

        val released = tx { service.expireOverdueHolds() }

        assertThat(released).containsExactly(SlotRef(stop.id, StopSlot.DEFAULT_NO))
        assertThat(tx { ReservationEntity.findById(overdueId)?.status }).isEqualTo(ReservationStatus.EXPIRED)
        assertThat(histories(overdueId)).containsExactly(ReservationStatus.EXPIRED to "선점 기간 만료")
    }

    @Test
    fun `기간이 지난 선점이 없으면 아무것도 풀지 않는다`() {
        every { reservationRepository.findExpiredHoldsForUpdate(any(), 10) } returns emptyList()

        assertThat(tx { service.expireOverdueHolds() }).isEmpty()
    }

    @Test
    fun `관리자는 예약을 EXPIRED 로 직접 바꿀 수 없다`() {
        val reservationId = saveReservation()
        stubFindForUpdate(reservationId)

        assertRejected(ReservationResult.RESERVATION_INVALID_STATE_TRANSITION) {
            service.updateReservationStatus(reservationId, ReservationStatus.EXPIRED, note = null)
        }
    }

    @Test
    fun `거절로 바꾸면 이력에 메모를 남기고 광고면을 푼다`() {
        val reservationId = saveReservation()
        stubFindForUpdate(reservationId)

        val change = tx { service.updateReservationStatus(reservationId, ReservationStatus.REJECTED, note = "연락 두절") }

        assertThat(change.values.before).isEqualTo(mapOf("status" to "PENDING"))
        assertThat(change.values.after).isEqualTo(mapOf("status" to "REJECTED"))
        assertThat(change.released).isEqualTo(SlotRef(stop.id, StopSlot.DEFAULT_NO))
        assertThat(histories(reservationId)).containsExactly(ReservationStatus.REJECTED to "연락 두절")
    }

    @Test
    fun `상담 중으로 바꾸면 광고면을 풀지 않는다`() {
        val reservationId = saveReservation()
        stubFindForUpdate(reservationId)

        val change = tx { service.updateReservationStatus(reservationId, ReservationStatus.CONSULTING, note = null) }

        assertThat(change.released).isNull()
        assertThat(tx { ReservationEntity.findById(reservationId)?.holdExpiresAt }).isAfter(OffsetDateTime.now().plusDays(6))
    }

    @Test
    fun `이미 끝난 예약은 취소할 수 없다`() {
        val reservationId = saveReservation(status = ReservationStatus.REJECTED)
        every { reservationRepository.findByIdAndMemberIdForUpdate(reservationId, memberId) } answers
            { ReservationEntity.findById(reservationId) }

        assertRejected(ReservationResult.RESERVATION_NOT_CANCELLABLE) { service.cancelReservation(memberId, reservationId) }
    }

    @Test
    fun `담당자를 바꾸면 이전 담당자와 새 담당자를 돌려준다`() {
        val reservationId = saveReservation()
        val assigneeId = UUID.randomUUID()
        stubFindForUpdate(reservationId)

        val change = tx { service.assignReservation(reservationId, assigneeId) }

        assertThat(change.before).isEqualTo(mapOf("assigneeId" to null))
        assertThat(change.after).isEqualTo(mapOf("assigneeId" to assigneeId.toString()))
        assertThat(tx { ReservationEntity.findById(reservationId)?.assigneeId }).isEqualTo(assigneeId)
    }

    @Test
    fun `관리자 상세 조회는 없는 예약을 RESERVATION_NOT_FOUND 로 거절한다`() {
        val unknownId = UUID.randomUUID()
        every { reservationRepository.findById(unknownId) } returns null

        assertRejected(ReservationResult.RESERVATION_NOT_FOUND) { service.getReservationDetailForAdmin(unknownId) }
    }
}
