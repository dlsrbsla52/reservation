package com.media.bus.iam.port.dto.booking

import java.time.LocalDate
import java.time.OffsetDateTime
import java.util.*

/** 파트너 부킹 신청 (`ReservationPartnerPort` 입력). 고른 정류장 모두가 병원명·시작일·담당자를 같이 쓰고, 개월 수는 stopContractMonths에 없는 정류장만 contractMonths를 쓴다 */
data class PartnerBookingCreateCommand(
    val agencyId: UUID,
    val requesterId: UUID,
    val stopIds: List<UUID>,
    val desiredStartDate: LocalDate,
    val contractMonths: Int,
    val advertiserName: String,
    val contactName: String,
    val contactPhone: String,
    val contactEmail: String,
    val memo: String?,
    val stopContractMonths: Map<UUID, Int> = emptyMap(),
)

/** 신청 결과 (`ReservationPartnerPort` 응답). results는 요청 순서다. 모두 없는 정류장이거나 부킹할 수 없는 정류장이면 bookingGroupId가 null이다 */
data class PartnerBookingCreateInfo(
    val bookingGroupId: UUID?,
    val results: List<PartnerBookingCreateResult>,
)

/** 정류장 하나의 신청 결과 */
data class PartnerBookingCreateResult(
    val stopId: UUID,
    val success: Boolean,
    val bookingId: UUID?,
    val holdExpiresAt: OffsetDateTime?,
    val errorCode: String?,
    val message: String?,
)

/** 희망 시작일(개월 수가 있으면 그 기간) 기준의 정류장 상태. state는 AVAILABLE | BOOKED | OURS이고 booking은 OURS일 때만 있다 */
data class StopSlotStateInfo(
    val state: String,
    val booking: PartnerStopBooking?,
)

/** 우리 회사가 잡은 부킹의 요약. holdExpiresAt이 없으면 만료 없음이다 */
data class PartnerStopBooking(
    val bookingId: UUID,
    val status: String,
    val holdExpiresAt: OffsetDateTime?,
)

/** 현황판의 한 줄 (`ReservationPartnerPort` 응답). 다른 회사 것도 있으므로 회사·병원·담당자·만료 일시와 부킹·계약 ID를 더하지 않는다 */
data class BookingBoardStop(
    val stopId: UUID,
    val arsNo: String?,
    val stopName: String,
    val ours: Boolean,
    val status: String,
    val adEndDate: LocalDate?,
)

/** 파트너 부킹. 회사와 직원의 이름은 iam이 채운다. confirmation은 확정(CONFIRMED)일 때만 있다 */
data class PartnerBookingInfo(
    val bookingId: UUID,
    val bookingGroupId: UUID,
    val agencyId: UUID,
    val requesterId: UUID,
    val stopId: UUID,
    val arsNo: String?,
    val stopName: String,
    val status: String,
    val desiredStartDate: LocalDate,
    val contractMonths: Int?,
    val advertiserName: String,
    val contactName: String?,
    val contactPhone: String?,
    val contactEmail: String?,
    val memo: String?,
    val createdAt: OffsetDateTime,
    val holdExpiresAt: OffsetDateTime?,
    val decisionReason: String?,
    val confirmation: BookingConfirmationInfo?,
)

/** 직원이 마지막 신청에 쓴 담당자 (`ReservationPartnerPort` 응답) */
data class PartnerBookingContactInfo(
    val contactName: String,
    val contactPhone: String,
    val contactEmail: String,
)

/** 부킹 이력의 한 줄 */
data class BookingHistoryInfo(
    val action: String,
    val fromStatus: String?,
    val toStatus: String,
    val reason: String?,
    val holdExpiresAt: OffsetDateTime?,
    val actorType: String,
    val actorId: UUID?,
    val createdAt: OffsetDateTime,
)

/** 부킹 상세 */
data class PartnerBookingDetailInfo(
    val booking: PartnerBookingInfo,
    val history: List<BookingHistoryInfo>,
)

/** 회사의 동시 부킹 한도와 지금 쓰는 수 */
data class BookingQuotaInfo(
    val limit: Int,
    val used: Long,
)

/** 부킹 관리 검색 조건 (`PartnerBookingAdminPort` 입력). status는 부킹 상태 이름이고, endedOnly가 참이면 확정 종료일이 지난 확정만 */
data class PartnerBookingSearch(
    val status: String?,
    val agencyId: UUID?,
    val bookingGroupId: UUID?,
    val keyword: String?,
    val createdFrom: LocalDate?,
    val createdTo: LocalDate?,
    val confirmGroupId: UUID?,
    val endedOnly: Boolean?,
)
