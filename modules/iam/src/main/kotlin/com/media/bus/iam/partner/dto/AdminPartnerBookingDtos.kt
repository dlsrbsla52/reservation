package com.media.bus.iam.partner.dto

import com.fasterxml.jackson.annotation.JsonProperty
import com.media.bus.iam.sales.zone.entity.enums.ZoneJudgement
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.NotNull
import jakarta.validation.constraints.Size
import java.time.LocalDate
import java.time.OffsetDateTime
import java.util.*

/** 부킹 승인 요청 */
data class ApprovePartnerBookingsRequest(
    @field:Size(min = 1, max = 100, message = "부킹은 1건 이상 100건 이하로 선택해주세요.")
    val bookingIds: List<UUID>,
    @field:Size(max = 500, message = "사유는 500자 이하로 입력해주세요.")
    val reason: String?,
)

/** 부킹 반려 요청 */
data class RejectPartnerBookingsRequest(
    @field:Size(min = 1, max = 100, message = "부킹은 1건 이상 100건 이하로 선택해주세요.")
    val bookingIds: List<UUID>,
    @field:NotBlank(message = "사유를 입력해주세요.")
    @field:Size(max = 500, message = "사유는 500자 이하로 입력해주세요.")
    val reason: String,
)

/** 부킹 확정 취소 요청 */
data class CancelPartnerBookingApprovalsRequest(
    @field:Size(min = 1, max = 100, message = "부킹은 1건 이상 100건 이하로 선택해주세요.")
    val bookingIds: List<UUID>,
    @field:NotBlank(message = "사유를 입력해주세요.")
    @field:Size(max = 500, message = "사유는 500자 이하로 입력해주세요.")
    val reason: String,
)

/** 부킹 기한 연장 요청 */
data class ExtendPartnerBookingsRequest(
    @field:Size(min = 1, max = 100, message = "부킹은 1건 이상 100건 이하로 선택해주세요.")
    val bookingIds: List<UUID>,
    @field:NotNull(message = "만료 일시를 입력해주세요.")
    val holdExpiresAt: OffsetDateTime,
)

/** 관리자가 보는 부킹 */
data class AdminPartnerBooking(
    val bookingId: UUID,
    val bookingGroupId: UUID,
    val agencyId: UUID,
    val agencyName: String,
    val requesterId: UUID,
    val requesterName: String,
    val stopId: UUID,
    val standardStopId: String,
    val arsNo: String?,
    val stopName: String,
    @get:JsonProperty("xCrd")
    val xCrd: String?,
    @get:JsonProperty("yCrd")
    val yCrd: String?,
    val salesGrade: String?,
    val zoneJudgement: ZoneJudgement,
    val status: String,
    val desiredStartDate: LocalDate,
    val advertiserName: String?,
    val memo: String?,
    val createdAt: OffsetDateTime,
    val holdExpiresAt: OffsetDateTime?,
    val decisionReason: String?,
)

/** 관리자가 보는 이력. 자동 만료는 actorId와 actorName이 없다 */
data class AdminPartnerBookingHistory(
    val action: String,
    val fromStatus: String?,
    val toStatus: String,
    val reason: String?,
    val holdExpiresAt: OffsetDateTime?,
    val actorType: String,
    val actorId: UUID?,
    val actorName: String?,
    val createdAt: OffsetDateTime,
)

/** 관리자가 보는 부킹 상세 */
data class AdminPartnerBookingDetail(
    val booking: AdminPartnerBooking,
    val history: List<AdminPartnerBookingHistory>,
)

/** 부킹 한 건의 처리 결과 */
data class BookingProcessResult(
    val bookingId: UUID,
    val success: Boolean,
    val errorCode: String?,
    val message: String?,
)

/** 여러 부킹의 처리 결과. results는 요청 순서다 */
data class BookingProcessResponse(
    val successCount: Int,
    val failureCount: Int,
    val results: List<BookingProcessResult>,
)
