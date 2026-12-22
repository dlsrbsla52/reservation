package com.media.bus.iam.partner.dto

import com.media.bus.iam.port.dto.booking.PartnerBookingCreateResult
import com.media.bus.iam.port.dto.booking.PartnerStopBooking
import io.swagger.v3.oas.annotations.media.Schema
import jakarta.validation.constraints.NotNull
import jakarta.validation.constraints.Size
import java.time.LocalDate
import java.time.OffsetDateTime
import java.util.*

/** 로그인한 파트너와 회사, 동시 부킹 한도 */
data class PartnerMe(
    val memberId: UUID,
    val loginId: String,
    val memberName: String,
    val agencyId: UUID,
    val agencyName: String,
    val bookingLimit: Int,
    val bookingCount: Long,
)

/** 정류장 검색 결과. ourBooking은 우리 회사가 잡았을 때만 있다 */
data class PartnerStop(
    val stopId: UUID,
    val standardStopId: String,
    val arsNo: String?,
    val stopName: String,
    @param:Schema(description = "AVAILABLE | BOOKED | OURS | OUT_OF_ZONE")
    val state: String,
    val ourBooking: PartnerStopBooking?,
)

/** 부킹 신청 요청 */
data class CreatePartnerBookingRequest(
    @field:Size(min = 1, max = 100, message = "정류장은 1곳 이상 100곳 이하로 선택해주세요.")
    val stopIds: List<UUID>,
    @field:NotNull(message = "희망 시작일을 입력해주세요.")
    val desiredStartDate: LocalDate,
    @field:Size(max = 100, message = "광고주 이름은 100자 이하로 입력해주세요.")
    val advertiserName: String?,
    @field:Size(max = 500, message = "메모는 500자 이하로 입력해주세요.")
    val memo: String?,
)

/** 부킹 신청 결과. 저장을 시도한 정류장이 하나도 없으면(모두 구역 밖이거나 등급이 없음) bookingGroupId가 없다 */
data class PartnerBookingCreateResponse(
    val bookingGroupId: UUID?,
    val successCount: Int,
    val failureCount: Int,
    val results: List<PartnerBookingCreateResult>,
)

/** 우리 회사 부킹. holdExpiresAt이 없으면 만료 없음이고, approval은 가부킹 완료(APPROVED)일 때만 있다 */
data class PartnerBooking(
    val bookingId: UUID,
    val bookingGroupId: UUID,
    val stopId: UUID,
    val arsNo: String?,
    val stopName: String,
    val status: String,
    val desiredStartDate: LocalDate,
    val advertiserName: String?,
    val memo: String?,
    val requesterName: String,
    val createdAt: OffsetDateTime,
    val holdExpiresAt: OffsetDateTime?,
    val decisionReason: String?,
    val approval: PartnerBookingApproval?,
)

/** 파트너가 보는 승인 정보. 계약 대상의 사업자등록번호·주소·메모는 담지 않는다 */
data class PartnerBookingApproval(
    val groupId: UUID,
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
