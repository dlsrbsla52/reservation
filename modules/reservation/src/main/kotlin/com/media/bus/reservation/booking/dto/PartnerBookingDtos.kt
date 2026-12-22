package com.media.bus.reservation.booking.dto

import com.media.bus.reservation.booking.entity.enums.BookingAction
import com.media.bus.reservation.booking.entity.enums.BookingActorType
import com.media.bus.reservation.reservation.entity.enums.ReservationStatus
import java.time.LocalDate
import java.time.OffsetDateTime
import java.util.*

/** 파트너 부킹 신청. 회사와 계정은 로그인 정보에서 온다 */
data class CreatePartnerBookingCommand(
    val agencyId: UUID,
    val requesterId: UUID,
    val stopIds: List<UUID>,
    val desiredStartDate: LocalDate,
    val advertiserName: String?,
    val memo: String?,
)

/** 신청 한 번의 결과. items는 요청 순서다 */
data class PartnerBookingBatch(
    val bookingGroupId: UUID,
    val items: List<PartnerBookingItem>,
)

/** 정류장 하나의 신청 결과 */
data class PartnerBookingItem(
    val stopId: UUID,
    val success: Boolean,
    val bookingId: UUID?,
    val holdExpiresAt: OffsetDateTime?,
    val errorCode: String?,
    val message: String?,
)

/** 희망 시작일 기준의 정류장 상태 */
sealed interface SlotState {

    /** 부킹할 수 있음 */
    data object Available : SlotState

    /** 다른 곳에서 잡았거나 계약 중 */
    data object Booked : SlotState

    /** 우리 회사가 잡음. holdExpiresAt이 null이면 만료 없음이다 */
    data class Ours(
        val bookingId: UUID,
        val status: ReservationStatus,
        val holdExpiresAt: OffsetDateTime?,
    ) : SlotState
}

/** 현황판의 한 줄. 정류장과 우리 회사 것인지만 담는다 */
data class BookingBoardRow(
    val stopId: UUID,
    val arsNo: String?,
    val stopName: String,
    val ours: Boolean,
)

/** 파트너 부킹. decisionReason은 마지막 승인·반려·가부킹 취소의 사유, approval은 가부킹 완료(APPROVED)일 때만 있다 */
data class PartnerBookingView(
    val bookingId: UUID,
    val bookingGroupId: UUID,
    val agencyId: UUID,
    val requesterId: UUID,
    val stopId: UUID,
    val arsNo: String?,
    val stopName: String,
    val status: ReservationStatus,
    val desiredStartDate: LocalDate,
    val advertiserName: String?,
    val memo: String?,
    val createdAt: OffsetDateTime,
    val holdExpiresAt: OffsetDateTime?,
    val decisionReason: String?,
    val approval: BookingApprovalView?,
)

/** 부킹 이력의 한 줄 */
data class BookingHistoryView(
    val action: BookingAction,
    val fromStatus: ReservationStatus?,
    val toStatus: ReservationStatus,
    val reason: String?,
    val holdExpiresAt: OffsetDateTime?,
    val actorType: BookingActorType,
    val actorId: UUID?,
    val createdAt: OffsetDateTime,
)

/** 부킹 상세. history는 오래된 것부터다 */
data class PartnerBookingDetailView(
    val booking: PartnerBookingView,
    val history: List<BookingHistoryView>,
)

/** 부킹 관리 검색 조건. 날짜는 신청일(한국 날짜)이고 양 끝을 포함한다. endedOnly면 가부킹 완료 중 승인 종료일이 오늘(한국)보다 앞인 것만 */
data class PartnerBookingSearchCondition(
    val status: ReservationStatus?,
    val agencyId: UUID?,
    val bookingGroupId: UUID?,
    val keyword: String?,
    val createdFrom: LocalDate?,
    val createdTo: LocalDate?,
    val approvalGroupId: UUID?,
    val endedOnly: Boolean,
)

/** 회사의 동시 부킹 한도와 지금 쓰는 수 */
data class BookingQuota(
    val limit: Int,
    val used: Long,
)
