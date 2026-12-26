package com.media.bus.reservation.booking.dto

import com.media.bus.common.entity.common.BaseEnum
import com.media.bus.reservation.booking.entity.enums.BookingAction
import com.media.bus.reservation.booking.entity.enums.BookingActorType
import com.media.bus.reservation.reservation.entity.enums.ReservationStatus
import jakarta.validation.constraints.Email
import jakarta.validation.constraints.Max
import jakarta.validation.constraints.Min
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Pattern
import jakarta.validation.constraints.Size
import java.time.LocalDate
import java.time.OffsetDateTime
import java.util.*

/** 파트너 부킹 신청. 회사와 계정은 로그인 정보에서 온다. 고른 정류장 모두가 병원명·시작일·담당자를 같이 쓰고, 개월 수(1~60)는 stopContractMonths에 없는 정류장만 contractMonths를 쓴다 */
data class CreatePartnerBookingCommand(
    val agencyId: UUID,
    val requesterId: UUID,
    val stopIds: List<UUID>,
    val desiredStartDate: LocalDate,
    @field:Min(1)
    @field:Max(60)
    val contractMonths: Int,
    @field:NotBlank
    @field:Size(max = 100)
    val advertiserName: String,
    @field:NotBlank
    @field:Size(max = 50)
    val contactName: String,
    @field:NotBlank
    @field:Pattern(regexp = CONTACT_PHONE_PATTERN)
    val contactPhone: String,
    @field:NotBlank
    @field:Email
    @field:Size(max = 100)
    val contactEmail: String,
    @field:Size(max = 500)
    val memo: String?,
    val stopContractMonths: Map<UUID, Int> = emptyMap(),
) {

    /** 그 정류장의 계약 개월 수 */
    fun contractMonthsOf(stopId: UUID): Int = stopContractMonths[stopId] ?: contractMonths
}

const val CONTACT_PHONE_PATTERN = "^(?=.*[0-9])[0-9-]{9,20}$"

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

/** 희망 시작일(개월 수가 있으면 그 기간) 기준의 정류장 상태 */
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

/** 현황판의 한 줄. 다른 회사 것도 나오므로 회사·병원·담당자·만료 일시와 부킹·계약 ID는 담지 않는다. adEndDate는 확정과 계약에만 있다 */
data class BookingBoardRow(
    val stopId: UUID,
    val arsNo: String?,
    val stopName: String,
    val ours: Boolean,
    val status: BookingBoardStatus,
    val adEndDate: LocalDate?,
)

/** 현황판의 상태. 회원 예약의 상담 대기·상담 중은 PENDING이다 */
enum class BookingBoardStatus(
    override val displayName: String,
) : BaseEnum {
    PENDING("가부킹 신청"),
    APPROVED("가부킹 완료"),
    CONFIRMED("확정"),
    CONTRACTED("계약 중"),
    ;

    companion object {

        fun fromName(name: String): BookingBoardStatus? = BaseEnum.fromName<BookingBoardStatus>(name)
    }
}

/** 파트너 부킹. decisionReason은 마지막 승인·반려·가부킹 취소·확정 되돌리기의 사유, confirmation은 확정(CONFIRMED)일 때만 있다 */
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
    val contractMonths: Int?,
    val advertiserName: String,
    val contactName: String?,
    val contactPhone: String?,
    val contactEmail: String?,
    val memo: String?,
    val createdAt: OffsetDateTime,
    val holdExpiresAt: OffsetDateTime?,
    val decisionReason: String?,
    val confirmation: BookingConfirmationView?,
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

/** 부킹 관리 검색 조건. 날짜는 신청일(한국 날짜)이고 양 끝을 포함한다. endedOnly면 확정 중 확정 그룹의 종료일이 오늘(한국)보다 앞인 것만 */
data class PartnerBookingSearchCondition(
    val status: ReservationStatus?,
    val agencyId: UUID?,
    val bookingGroupId: UUID?,
    val keyword: String?,
    val createdFrom: LocalDate?,
    val createdTo: LocalDate?,
    val confirmGroupId: UUID?,
    val endedOnly: Boolean,
)

/** 회사의 동시 부킹 한도와 지금 쓰는 수 */
data class BookingQuota(
    val limit: Int,
    val used: Long,
)
