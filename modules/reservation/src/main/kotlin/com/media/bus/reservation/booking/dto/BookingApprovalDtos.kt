package com.media.bus.reservation.booking.dto

import java.time.LocalDate
import java.time.OffsetDateTime
import java.util.*

/** 승인과 미리 확인의 입력. 기간은 한국 날짜이고 양 끝을 포함한다. 시작일은 오늘 이후, 종료일은 시작일 이후다 */
data class ApproveBookingsCommand(
    val bookingIds: List<UUID>,
    val contractStartDate: LocalDate,
    val contractEndDate: LocalDate,
    val contractTargetId: UUID,
    val reason: String?,
)

/** 승인 정보 수정의 입력. 시작일에 "오늘 이후" 조건이 없다 */
data class UpdateApprovalCommand(
    val bookingIds: List<UUID>,
    val contractStartDate: LocalDate,
    val contractEndDate: LocalDate,
    val contractTargetId: UUID,
)

/** 부킹의 승인 정보(승인 그룹의 값) */
data class BookingApprovalView(
    val groupId: UUID,
    val contractTargetId: UUID,
    val contractTargetName: String,
    val contractStartDate: LocalDate,
    val contractEndDate: LocalDate,
)

/** 승인 기간과 겹친 계약. 계약자 이름은 iam이 memberId로 채우고 회원이 없으면 contractName을 쓴다. endDate는 종료 일시 1초 전의 한국 날짜다 */
data class ApprovalConflict(
    val contractId: UUID,
    val memberId: UUID?,
    val contractName: String,
    val startDate: LocalDate,
    val endDate: LocalDate,
)

/** 승인하지 못한 부킹 한 건. 코드는 하나만 준다(R0017 → R0006 → R0008). conflicts는 R0008일 때만 채운다 */
data class ApprovalFailure(
    val bookingId: UUID,
    val stopName: String?,
    val errorCode: String,
    val message: String,
    val conflicts: List<ApprovalConflict>,
)

/** 승인과 미리 확인의 결과. 요청 전체를 거절할 때는 이 값이 아니라 BusinessException이다 */
sealed interface ApprovalResult {

    /** 모두 승인했다. 미리 확인이면 groupId가 null이다 */
    data class Approved(
        val groupId: UUID?,
    ) : ApprovalResult

    /** 하나라도 걸려 아무것도 저장하지 않았다. failures는 요청 순서다 */
    data class Rejected(
        val failures: List<ApprovalFailure>,
    ) : ApprovalResult
}

/** 승인 정보 수정의 결과 */
sealed interface ApprovalUpdateResult {

    /** 새 그룹으로 옮겼다. previousGroups는 옮겨 온 부킹들이 있던 앞 그룹이다(감사 로그의 앞 값) */
    data class Updated(
        val groupId: UUID,
        val previousGroups: List<BookingApprovalView>,
    ) : ApprovalUpdateResult

    /** 하나라도 걸려 아무것도 바꾸지 않았다. failures는 요청 순서다 */
    data class Rejected(
        val failures: List<ApprovalFailure>,
    ) : ApprovalUpdateResult
}

/** 파트너 부킹 설정. defaultHoldDays가 null이면 만료 없음이고, 한 번도 저장하지 않았으면 updatedBy와 updatedAt도 null이다 */
data class PartnerBookingSettingView(
    val defaultHoldDays: Int?,
    val updatedBy: UUID?,
    val updatedAt: OffsetDateTime?,
)
