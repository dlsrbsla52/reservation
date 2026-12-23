package com.media.bus.iam.partner.dto

import com.fasterxml.jackson.annotation.JsonProperty
import com.media.bus.common.exceptions.BusinessException
import com.media.bus.common.result.type.CommonResult
import io.swagger.v3.oas.annotations.media.Schema
import jakarta.validation.Valid
import jakarta.validation.constraints.Digits
import jakarta.validation.constraints.Max
import jakarta.validation.constraints.Min
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.NotNull
import jakarta.validation.constraints.Positive
import jakarta.validation.constraints.Size
import java.math.BigDecimal
import java.time.LocalDate
import java.time.OffsetDateTime
import java.util.*

/** 가부킹 승인 요청. 건별로 처리하고 사유는 비워도 된다 */
data class ApprovePartnerBookingsRequest(
    @field:Size(min = 1, max = 100, message = "부킹은 1건 이상 100건 이하로 선택해주세요.")
    val bookingIds: List<UUID>,
    @field:Size(max = 500, message = "사유는 500자 이하로 입력해주세요.")
    val reason: String?,
) {

    init {
        rejectNullElements(bookingIds)
    }
}

/** 확정과 미리 확인 요청. 같은 회사의 가부킹 완료만 함께 보낸다. 기간은 한국 날짜이고 양 끝을 포함한다. items에 없는 부킹은 자동으로 채운 값을 쓴다 */
data class ConfirmPartnerBookingsRequest(
    @field:Size(min = 1, max = 100, message = "부킹은 1건 이상 100건 이하로 선택해주세요.")
    val bookingIds: List<UUID>,
    @field:NotNull(message = "계약 대상을 선택해주세요.")
    val contractTargetId: UUID,
    @field:NotNull(message = "부킹일을 입력해주세요.")
    val bookingDate: LocalDate,
    @field:NotNull(message = "광고 시작일을 입력해주세요.")
    val contractStartDate: LocalDate,
    @field:NotNull(message = "광고 종료일을 입력해주세요.")
    val contractEndDate: LocalDate,
    @field:NotBlank(message = "납부 방식을 선택해주세요.")
    @param:Schema(description = "MONTHLY | LUMP_SUM")
    val paymentType: String,
    @field:Valid
    @field:Size(max = 100, message = "항목은 100건 이하로 보내주세요.")
    val items: List<ConfirmPartnerBookingItem>?,
) {

    init {
        rejectNullElements(bookingIds, items)
    }
}

/** 확정할 부킹 한 건에 사람이 넣는 값. 단가는 화면에서 사람이 바꾼 것만 보낸다 */
data class ConfirmPartnerBookingItem(
    @field:NotNull(message = "부킹을 선택해주세요.")
    val bookingId: UUID,
    @field:Positive(message = "단가는 0보다 커야 합니다.")
    @field:Digits(integer = 13, fraction = 0, message = "단가는 원 단위로 입력해주세요.")
    val unitPrice: BigDecimal?,
    @field:Size(max = 100, message = "지역은 100자 이하로 입력해주세요.")
    val regionName: String?,
    @field:Size(max = 500, message = "시안은 500자 이하로 입력해주세요.")
    val creativeNote: String?,
    @field:Size(max = 500, message = "관리보고일자는 500자 이하로 입력해주세요.")
    val reportNote: String?,
    @field:Size(max = 500, message = "교체는 500자 이하로 입력해주세요.")
    val replacementNote: String?,
    @field:Size(max = 500, message = "비고는 500자 이하로 입력해주세요.")
    val note: String?,
)

/** 확정 정보 수정 요청. 같은 회사의 확정만 함께 보낸다. items에 없는 부킹은 지금 단가와 지역을 그대로 둔다 */
data class UpdatePartnerBookingConfirmRequest(
    @field:Size(min = 1, max = 100, message = "부킹은 1건 이상 100건 이하로 선택해주세요.")
    val bookingIds: List<UUID>,
    @field:NotNull(message = "계약 대상을 선택해주세요.")
    val contractTargetId: UUID,
    @field:NotNull(message = "부킹일을 입력해주세요.")
    val bookingDate: LocalDate,
    @field:NotNull(message = "광고 시작일을 입력해주세요.")
    val contractStartDate: LocalDate,
    @field:NotNull(message = "광고 종료일을 입력해주세요.")
    val contractEndDate: LocalDate,
    @field:NotBlank(message = "납부 방식을 선택해주세요.")
    @param:Schema(description = "MONTHLY | LUMP_SUM")
    val paymentType: String,
    @field:Valid
    @field:Size(max = 100, message = "항목은 100건 이하로 보내주세요.")
    val items: List<UpdatePartnerBookingConfirmItem>?,
) {

    init {
        rejectNullElements(bookingIds, items)
    }
}

/** 확정 정보 수정에서 바꿀 단가와 지역. 글자 칸은 받지 않는다 */
data class UpdatePartnerBookingConfirmItem(
    @field:NotNull(message = "부킹을 선택해주세요.")
    val bookingId: UUID,
    @field:Positive(message = "단가는 0보다 커야 합니다.")
    @field:Digits(integer = 13, fraction = 0, message = "단가는 원 단위로 입력해주세요.")
    val unitPrice: BigDecimal?,
    @field:Size(max = 100, message = "지역은 100자 이하로 입력해주세요.")
    val regionName: String?,
)

/** 확정 줄의 글자 칸 수정 요청. 네 칸을 모두 보내 바꾸고 빠진 칸은 비운다 */
data class UpdatePartnerBookingConfirmNotesRequest(
    @field:Size(max = 500, message = "시안은 500자 이하로 입력해주세요.")
    val creativeNote: String?,
    @field:Size(max = 500, message = "관리보고일자는 500자 이하로 입력해주세요.")
    val reportNote: String?,
    @field:Size(max = 500, message = "교체는 500자 이하로 입력해주세요.")
    val replacementNote: String?,
    @field:Size(max = 500, message = "비고는 500자 이하로 입력해주세요.")
    val note: String?,
)

/** 확정 되돌리기 요청. 건별로 처리하고 사유는 필수다 */
data class RevertPartnerBookingConfirmsRequest(
    @field:Size(min = 1, max = 100, message = "부킹은 1건 이상 100건 이하로 선택해주세요.")
    val bookingIds: List<UUID>,
    @field:NotBlank(message = "사유를 입력해주세요.")
    @field:Size(max = 500, message = "사유는 500자 이하로 입력해주세요.")
    val reason: String,
) {

    init {
        rejectNullElements(bookingIds)
    }
}

/** 부킹 반려 요청 */
data class RejectPartnerBookingsRequest(
    @field:Size(min = 1, max = 100, message = "부킹은 1건 이상 100건 이하로 선택해주세요.")
    val bookingIds: List<UUID>,
    @field:NotBlank(message = "사유를 입력해주세요.")
    @field:Size(max = 500, message = "사유는 500자 이하로 입력해주세요.")
    val reason: String,
) {

    init {
        rejectNullElements(bookingIds)
    }
}

/** 가부킹 취소 요청 */
data class CancelPartnerBookingApprovalsRequest(
    @field:Size(min = 1, max = 100, message = "부킹은 1건 이상 100건 이하로 선택해주세요.")
    val bookingIds: List<UUID>,
    @field:NotBlank(message = "사유를 입력해주세요.")
    @field:Size(max = 500, message = "사유는 500자 이하로 입력해주세요.")
    val reason: String,
) {

    init {
        rejectNullElements(bookingIds)
    }
}

/** 기한 변경 요청. noExpiry가 참이면 만료 없음이고 아니면 holdExpiresAt이 있어야 한다. 둘 다 있거나 둘 다 없으면 400이다 */
data class ChangePartnerBookingHoldRequest(
    @field:Size(min = 1, max = 100, message = "부킹은 1건 이상 100건 이하로 선택해주세요.")
    val bookingIds: List<UUID>,
    val noExpiry: Boolean?,
    val holdExpiresAt: OffsetDateTime?,
) {

    init {
        rejectNullElements(bookingIds)
    }
}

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

/** 관리자가 보는 확정 정보. 기간은 한국 날짜이고 양 끝을 포함한다. 등급·단가·지역은 확정한 때의 값이다 */
data class AdminBookingConfirmation(
    val groupId: UUID,
    val contractTargetId: UUID,
    val contractTargetName: String,
    val bookingDate: LocalDate,
    val contractStartDate: LocalDate,
    val contractEndDate: LocalDate,
    @param:Schema(description = "MONTHLY | LUMP_SUM")
    val paymentType: String,
    val grade: String,
    val unitPrice: BigDecimal,
    @param:Schema(description = "MANUAL | STOP | GRADE")
    val unitPriceSource: String,
    val regionName: String?,
    val creativeNote: String?,
    val reportNote: String?,
    val replacementNote: String?,
    val note: String?,
)

/** 관리자가 보는 부킹. holdExpiresAt이 없으면 만료 없음이고, confirmation은 확정(CONFIRMED)일 때만 있다. regionName은 정류장의 지금 지역 이름이다 */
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
    val regionName: String?,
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
    val confirmation: AdminBookingConfirmation?,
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

/** 확정 기간과 겹친 계약. 계약자는 회원 이름이고 회원이 없으면 계약 이름이다. endDate는 종료 일시 1초 전의 한국 날짜다 */
data class BookingConfirmConflict(
    val contractId: UUID,
    val contractorName: String,
    val startDate: LocalDate,
    val endDate: LocalDate,
)

/** 확정하지 못한 부킹 한 건. 코드는 R0017 → R0006 → A0063 → R0015 → R0020 → R0008 순서로 하나만 준다 */
data class BookingConfirmFailure(
    val bookingId: UUID,
    val stopName: String?,
    val errorCode: String,
    val message: String,
    val conflicts: List<BookingConfirmConflict>,
)

/** 확정할 부킹 한 건에 서버가 정한 값. 미리 확인 응답으로 화면이 칸을 채운다. 없는 부킹은 stopName이 빈 문자열이다 */
data class BookingConfirmItem(
    val bookingId: UUID,
    val arsNo: String?,
    val stopName: String,
    val grade: String?,
    val unitPrice: BigDecimal?,
    @param:Schema(description = "MANUAL | STOP | GRADE")
    val unitPriceSource: String?,
    val regionName: String?,
)

/** 확정·미리 확인·확정 정보 수정의 결과. 미리 확인은 confirmGroupId가 없고 confirmed는 확정할 수 있는지다. items는 bookingIds 순서이고 확정 정보 수정에서는 비어 있다 */
data class BookingConfirmResponse(
    val confirmed: Boolean,
    val confirmGroupId: UUID?,
    val items: List<BookingConfirmItem>,
    val failures: List<BookingConfirmFailure>,
)

/** 요청 목록에 null 원소가 있으면 400이다. MVC의 Jackson은 목록 원소의 Kotlin nullability를 보지 않는다 */
private fun rejectNullElements(vararg lists: List<*>?) {
    if (lists.any { list -> list.orEmpty().any { it == null } }) throw BusinessException(CommonResult.VALIDATION_FAIL)
}
