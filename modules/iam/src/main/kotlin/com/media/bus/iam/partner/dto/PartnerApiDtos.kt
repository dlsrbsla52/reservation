package com.media.bus.iam.partner.dto

import com.media.bus.common.exceptions.BusinessException
import com.media.bus.common.result.type.CommonResult
import com.media.bus.iam.port.dto.booking.PartnerBookingCreateResult
import com.media.bus.iam.port.dto.booking.PartnerStopBooking
import io.swagger.v3.oas.annotations.media.Schema
import jakarta.validation.constraints.Email
import jakarta.validation.constraints.Max
import jakarta.validation.constraints.Min
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.NotNull
import jakarta.validation.constraints.Pattern
import jakarta.validation.constraints.Size
import java.time.LocalDate
import java.time.OffsetDateTime
import java.util.*

/** 로그인한 파트너와 회사, 동시 부킹 한도. lastContact는 이 직원이 마지막 신청에 쓴 담당자이고 신청한 적이 없으면 없다 */
data class PartnerMe(
    val memberId: UUID,
    val loginId: String,
    val memberName: String,
    val agencyId: UUID,
    val agencyName: String,
    val bookingLimit: Int,
    val bookingCount: Long,
    val lastContact: PartnerContact?,
)

/** 신청에 쓰는 담당자 */
data class PartnerContact(
    val contactName: String,
    val contactPhone: String,
    val contactEmail: String,
)

/** 정류장 검색 결과. ourBooking은 우리 회사가 잡았을 때만 있다 */
data class PartnerStop(
    val stopId: UUID,
    val standardStopId: String,
    val arsNo: String?,
    val stopName: String,
    @param:Schema(description = "AVAILABLE | BOOKED | OURS")
    val state: String,
    val ourBooking: PartnerStopBooking?,
)

/** 부킹 현황판의 한 줄. 다른 회사 것도 있으므로 회사·병원·담당자·만료 일시와 부킹·계약 ID를 더하지 않는다. regionName은 지역이 없는 정류장이면 없다 */
data class PartnerBoardStop(
    val stopId: UUID,
    val arsNo: String?,
    val stopName: String,
    val ours: Boolean,
    @param:Schema(description = "PENDING | APPROVED | CONFIRMED | CONTRACTED")
    val status: String,
    @param:Schema(description = "광고 종료일(포함). CONFIRMED와 CONTRACTED에만 있다")
    val adEndDate: LocalDate?,
    val regionName: String?,
)

/** 부킹 신청 요청. 고른 정류장 모두가 병원명·시작일·담당자를 같이 쓰고, 개월 수는 stopContractMonths에 없는 정류장만 contractMonths를 쓴다. 연락처는 숫자와 하이픈 9~20자다 */
data class CreatePartnerBookingRequest(
    @field:Size(min = 1, max = 100, message = "정류장은 1곳 이상 100곳 이하로 선택해주세요.")
    val stopIds: List<UUID>,
    @field:NotNull(message = "희망 시작일을 입력해주세요.")
    val desiredStartDate: LocalDate,
    @field:NotNull(message = "계약 개월 수를 입력해주세요.")
    @field:Min(value = 1, message = "계약 개월 수는 1개월 이상 60개월 이하로 입력해주세요.")
    @field:Max(value = 60, message = "계약 개월 수는 1개월 이상 60개월 이하로 입력해주세요.")
    val contractMonths: Int,
    @field:NotBlank(message = "병원명을 입력해주세요.")
    @field:Size(max = 100, message = "병원명은 100자 이하로 입력해주세요.")
    val advertiserName: String,
    @field:NotBlank(message = "담당자명을 입력해주세요.")
    @field:Size(max = 50, message = "담당자명은 50자 이하로 입력해주세요.")
    val contactName: String,
    @field:NotBlank(message = "연락처를 입력해주세요.")
    @field:Pattern(regexp = CONTACT_PHONE_PATTERN, message = "연락처는 숫자와 하이픈으로 9자 이상 20자 이하로 입력해주세요.")
    val contactPhone: String,
    @field:NotBlank(message = "메일을 입력해주세요.")
    @field:Email(message = "메일 형식이 올바르지 않습니다.")
    @field:Size(max = 100, message = "메일은 100자 이하로 입력해주세요.")
    val contactEmail: String,
    @field:Size(max = 500, message = "메모는 500자 이하로 입력해주세요.")
    val memo: String?,
    @param:Schema(description = "정류장마다 다른 계약 개월 수(정류장 ID → 1~60). 없는 정류장은 contractMonths를 쓴다")
    val stopContractMonths: Map<UUID, Int>? = null,
) {

    init {
        val ids: Collection<UUID?> = stopIds
        val months: Collection<Int?> = stopContractMonths.orEmpty().values
        if (ids.any { it == null } || months.any { it == null }) throw BusinessException(CommonResult.VALIDATION_FAIL)
    }
}

const val CONTACT_PHONE_PATTERN = "^(?=.*[0-9])[0-9-]{9,20}$"

/** 부킹 신청 결과. 저장을 시도한 정류장이 하나도 없으면(모두 없는 정류장이거나 부킹할 수 없는 정류장) bookingGroupId가 없다 */
data class PartnerBookingCreateResponse(
    val bookingGroupId: UUID?,
    val successCount: Int,
    val failureCount: Int,
    val results: List<PartnerBookingCreateResult>,
)

/** 우리 회사 부킹. holdExpiresAt이 없으면 만료 없음이고, confirmation은 확정(CONFIRMED)일 때만 있다. 담당자는 우리 회사와 관리자만 본다 */
data class PartnerBooking(
    val bookingId: UUID,
    val bookingGroupId: UUID,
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
    val requesterName: String,
    val createdAt: OffsetDateTime,
    val holdExpiresAt: OffsetDateTime?,
    val decisionReason: String?,
    val confirmation: PartnerBookingConfirmation?,
)

/** 파트너가 보는 확정 정보. 기간과 계약 대상 이름만 담고 단가·등급·대상의 번호와 주소는 담지 않는다 */
data class PartnerBookingConfirmation(
    val contractStartDate: LocalDate,
    val contractEndDate: LocalDate,
    val contractTargetName: String,
)

/** 파트너가 보는 이력. 처리한 관리자가 누구인지는 담지 않는다 */
data class PartnerBookingHistory(
    val action: String,
    val reason: String?,
    val holdExpiresAt: OffsetDateTime?,
    val actorType: String,
    val createdAt: OffsetDateTime,
)

/** 우리 회사 부킹 상세 */
data class PartnerBookingDetail(
    val booking: PartnerBooking,
    val history: List<PartnerBookingHistory>,
)
