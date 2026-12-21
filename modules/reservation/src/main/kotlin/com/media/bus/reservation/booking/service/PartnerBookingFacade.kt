package com.media.bus.reservation.booking.service

import com.media.bus.common.web.wrapper.PageResult
import com.media.bus.reservation.booking.dto.*
import com.media.bus.reservation.booking.lock.BookingLockPreparer
import com.media.bus.reservation.reservation.entity.enums.ReservationStatus
import com.media.bus.reservation.reservation.hold.StopHoldGate
import com.media.bus.reservation.reservation.service.StopResolutionService
import com.media.bus.reservation.support.ValueChange
import java.time.LocalDate
import java.time.OffsetDateTime
import java.util.*

/** 파트너 부킹 Facade. Redis 잠금, 잠금 행 준비, 기다림을 트랜잭션 밖에서 맡는다 */
class PartnerBookingFacade(
    private val stopResolutionService: StopResolutionService,
    private val partnerBookingService: PartnerBookingService,
    private val bookingLockPreparer: BookingLockPreparer,
    private val stopHoldGate: StopHoldGate,
) {

    /** 정류장마다 선착순으로 잡고 정류장별 결과를 돌려준다. 희망 시작일이 오늘보다 앞이면 전체를 거절한다 */
    fun create(command: CreatePartnerBookingCommand): PartnerBookingBatch = TODO()

    /** 정류장마다 상태를 돌려준다. 요청한 정류장은 모두 맵에 있다 */
    fun findSlotStates(
        stopIds: Collection<UUID>,
        startDate: LocalDate,
        agencyId: UUID,
    ): Map<UUID, SlotState> = TODO()

    /** 지금 잡혀 있는 정류장을 회원 예약까지 최신순으로 돌려준다 */
    fun findBoard(
        keyword: String?,
        agencyId: UUID,
        page: Int,
        size: Int,
    ): PageResult<BookingBoardRow> = TODO()

    /** 회사의 부킹을 최신순으로 돌려준다 */
    fun findPage(
        agencyId: UUID,
        keyword: String?,
        status: ReservationStatus?,
        page: Int,
        size: Int,
    ): PageResult<PartnerBookingView> = TODO()

    /** 다른 회사의 부킹이거나 없으면 R0017로 거절한다 */
    fun findDetail(agencyId: UUID, bookingId: UUID): PartnerBookingDetailView = TODO()

    /** 회사의 승인 전 부킹을 취소한다 */
    fun cancel(
        agencyId: UUID,
        requesterId: UUID,
        bookingId: UUID,
    ): Unit = TODO()

    /** 만료 시각이 지난 부킹은 쓰는 수에 넣지 않는다 */
    fun findQuota(agencyId: UUID): BookingQuota = TODO()

    /** 모든 회사의 부킹을 최신순으로 돌려준다 */
    fun searchForAdmin(
        condition: PartnerBookingSearchCondition,
        page: Int,
        size: Int,
    ): PageResult<PartnerBookingView> = TODO()

    /** 회원 예약이거나 없으면 R0017로 거절한다 */
    fun findDetailForAdmin(bookingId: UUID): PartnerBookingDetailView = TODO()

    /** 승인하고 그때부터 유지 기간을 다시 건다 */
    fun approve(
        adminId: UUID,
        bookingId: UUID,
        reason: String?,
    ): ValueChange = TODO()

    /** 승인 전 부킹을 반려한다 */
    fun reject(
        adminId: UUID,
        bookingId: UUID,
        reason: String,
    ): ValueChange = TODO()

    /** 확정된 부킹을 취소한다. 상태는 REJECTED가 된다 */
    fun cancelApproval(
        adminId: UUID,
        bookingId: UUID,
        reason: String,
    ): ValueChange = TODO()

    /** 확정된 부킹의 만료 일시를 뒤로 미룬다 */
    fun extend(
        adminId: UUID,
        bookingId: UUID,
        holdExpiresAt: OffsetDateTime,
    ): ValueChange = TODO()

    /** 파트너 부킹들을 한 번에 돌려준다. 없는 것과 회원 예약은 빠진다 */
    fun findByIds(bookingIds: Collection<UUID>): List<PartnerBookingView> = TODO()
}
