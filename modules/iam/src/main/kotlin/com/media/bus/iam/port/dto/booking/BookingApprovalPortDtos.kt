package com.media.bus.iam.port.dto.booking

import java.time.LocalDate
import java.time.OffsetDateTime
import java.util.*

/** 부킹의 승인 정보(승인 그룹의 값). 기간은 한국 날짜이고 양 끝을 포함한다 */
data class BookingApprovalInfo(
    val groupId: UUID,
    val contractTargetId: UUID,
    val contractTargetName: String,
    val contractStartDate: LocalDate,
    val contractEndDate: LocalDate,
)

/** 승인과 미리 확인의 입력 (`PartnerBookingAdminPort` 입력) */
data class BookingApprovalCommand(
    val bookingIds: List<UUID>,
    val contractStartDate: LocalDate,
    val contractEndDate: LocalDate,
    val contractTargetId: UUID,
    val reason: String?,
)

/** 승인 정보 수정의 입력 (`PartnerBookingAdminPort` 입력) */
data class BookingApprovalUpdateCommand(
    val bookingIds: List<UUID>,
    val contractStartDate: LocalDate,
    val contractEndDate: LocalDate,
    val contractTargetId: UUID,
)

/** 승인 기간과 겹친 계약. 계약자 이름은 iam이 memberId로 채우고 회원이 없으면 contractName을 쓴다. endDate는 종료 일시 1초 전의 한국 날짜다 */
data class BookingApprovalConflictInfo(
    val contractId: UUID,
    val memberId: UUID?,
    val contractName: String,
    val startDate: LocalDate,
    val endDate: LocalDate,
)

/** reservation이 승인하지 못한 부킹 한 건(R0017, R0006, R0008). conflicts는 R0008일 때만 있다 */
data class BookingApprovalFailureInfo(
    val bookingId: UUID,
    val stopName: String?,
    val errorCode: String,
    val message: String,
    val conflicts: List<BookingApprovalConflictInfo>,
)

/** 승인과 미리 확인의 결과. 요청 전체의 거절은 이 값이 아니라 예외다 */
sealed interface BookingApprovalOutcome {

    /** 모두 승인했다. 미리 확인이면 groupId가 null이다 */
    data class Approved(
        val groupId: UUID?,
    ) : BookingApprovalOutcome

    /** 하나라도 걸려 아무것도 저장하지 않았다. failures는 요청 순서다 */
    data class Rejected(
        val failures: List<BookingApprovalFailureInfo>,
    ) : BookingApprovalOutcome
}

/** 승인 정보 수정의 결과 */
sealed interface BookingApprovalUpdateOutcome {

    /** 새 그룹으로 옮겼다. previousGroups는 옮겨 온 부킹들이 있던 앞 그룹이다 */
    data class Updated(
        val groupId: UUID,
        val previousGroups: List<BookingApprovalInfo>,
    ) : BookingApprovalUpdateOutcome

    /** 하나라도 걸려 아무것도 바꾸지 않았다. failures는 요청 순서다 */
    data class Rejected(
        val failures: List<BookingApprovalFailureInfo>,
    ) : BookingApprovalUpdateOutcome
}

/** 파트너 부킹 설정. defaultHoldDays가 null이면 만료 없음이고, 한 번도 저장하지 않았으면 updatedBy와 updatedAt도 null이다 */
data class PartnerBookingSettingInfo(
    val defaultHoldDays: Int?,
    val updatedBy: UUID?,
    val updatedAt: OffsetDateTime?,
)
