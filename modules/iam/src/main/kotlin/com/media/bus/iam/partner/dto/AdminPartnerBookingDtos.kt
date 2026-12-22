package com.media.bus.iam.partner.dto

import com.fasterxml.jackson.annotation.JsonProperty
import com.media.bus.iam.sales.zone.entity.enums.ZoneJudgement
import jakarta.validation.constraints.Max
import jakarta.validation.constraints.Min
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.NotNull
import jakarta.validation.constraints.Size
import java.time.LocalDate
import java.time.OffsetDateTime
import java.util.*

/** 가부킹 승인과 미리 확인 요청. 같은 회사의 부킹만 함께 보낸다. 기간은 한국 날짜이고 양 끝을 포함한다 */
data class ApprovePartnerBookingsRequest(
    @field:Size(min = 1, max = 100, message = "부킹은 1건 이상 100건 이하로 선택해주세요.")
    val bookingIds: List<UUID>,
    @field:NotNull(message = "계약 시작일을 입력해주세요.")
    val contractStartDate: LocalDate,
    @field:NotNull(message = "계약 종료일을 입력해주세요.")
    val contractEndDate: LocalDate,
    @field:NotNull(message = "계약 대상을 선택해주세요.")
    val contractTargetId: UUID,
    @field:Size(max = 500, message = "사유는 500자 이하로 입력해주세요.")
    val reason: String?,
)

/** 가부킹 완료의 승인 정보(기간·계약 대상) 수정 요청. 같은 회사의 가부킹 완료만 함께 보낸다 */
data class UpdatePartnerBookingApprovalRequest(
    @field:Size(min = 1, max = 100, message = "부킹은 1건 이상 100건 이하로 선택해주세요.")
    val bookingIds: List<UUID>,
    @field:NotNull(message = "계약 시작일을 입력해주세요.")
    val contractStartDate: LocalDate,
    @field:NotNull(message = "계약 종료일을 입력해주세요.")
    val contractEndDate: LocalDate,
    @field:NotNull(message = "계약 대상을 선택해주세요.")
    val contractTargetId: UUID,
)

/** 부킹 반려 요청 */
data class RejectPartnerBookingsRequest(
    @field:Size(min = 1, max = 100, message = "부킹은 1건 이상 100건 이하로 선택해주세요.")
    val bookingIds: List<UUID>,
    @field:NotBlank(message = "사유를 입력해주세요.")
    @field:Size(max = 500, message = "사유는 500자 이하로 입력해주세요.")
    val reason: String,
)

/** 가부킹 취소 요청 */
data class CancelPartnerBookingApprovalsRequest(
    @field:Size(min = 1, max = 100, message = "부킹은 1건 이상 100건 이하로 선택해주세요.")
    val bookingIds: List<UUID>,
    @field:NotBlank(message = "사유를 입력해주세요.")
    @field:Size(max = 500, message = "사유는 500자 이하로 입력해주세요.")
    val reason: String,
)

/** 기한 변경 요청. noExpiry가 참이면 만료 없음이고 아니면 holdExpiresAt이 있어야 한다. 둘 다 있거나 둘 다 없으면 400이다 */
data class ChangePartnerBookingHoldRequest(
    @field:Size(min = 1, max = 100, message = "부킹은 1건 이상 100건 이하로 선택해주세요.")
    val bookingIds: List<UUID>,
    val noExpiry: Boolean?,
    val holdExpiresAt: OffsetDateTime?,
)

/** 기본 유지 기간 변경 요청. noExpiry가 참이면 만료 없음이고 아니면 defaultHoldDays가 있어야 한다. 둘 다 있거나 둘 다 없으면 400이다 */
data class UpdatePartnerBookingSettingRequest(
    val noExpiry: Boolean?,
    @field:Min(value = 1, message = "기본 유지 기간은 1일 이상 365일 이하로 입력해주세요.")
    @field:Max(value = 365, message = "기본 유지 기간은 1일 이상 365일 이하로 입력해주세요.")
    val defaultHoldDays: Int?,
)

/** 파트너 부킹 설정. noExpiry가 참이면 defaultHoldDays가 없다 */
data class PartnerBookingSetting(
    val noExpiry: Boolean,
    val defaultHoldDays: Int?,
)

/** 관리자가 보는 승인 정보. 기간은 한국 날짜이고 양 끝을 포함한다 */
data class AdminBookingApproval(
    val groupId: UUID,
    val contractStartDate: LocalDate,
    val contractEndDate: LocalDate,
    val contractTargetId: UUID,
    val contractTargetName: String,
)

/** 관리자가 보는 부킹. holdExpiresAt이 없으면 만료 없음이고, approval은 가부킹 완료(APPROVED)일 때만 있다 */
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
    val approval: AdminBookingApproval?,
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

/** 승인 기간과 겹친 계약. 계약자는 회원 이름이고 회원이 없으면 계약 이름이다. endDate는 종료 일시 1초 전의 한국 날짜다 */
data class BookingApprovalConflict(
    val contractId: UUID,
    val contractorName: String,
    val startDate: LocalDate,
    val endDate: LocalDate,
)

/** 승인하지 못한 부킹 한 건. 코드는 R0017 → R0006 → A0063 → A0057 → R0015 → R0008 순서로 하나만 준다 */
data class BookingApprovalFailure(
    val bookingId: UUID,
    val stopName: String?,
    val errorCode: String,
    val message: String,
    val conflicts: List<BookingApprovalConflict>,
)

/** 승인·미리 확인·승인 정보 수정의 결과. 미리 확인은 approvalGroupId가 없고 approved는 승인할 수 있는지다 */
data class BookingApprovalResponse(
    val approved: Boolean,
    val approvalGroupId: UUID?,
    val failures: List<BookingApprovalFailure>,
)
