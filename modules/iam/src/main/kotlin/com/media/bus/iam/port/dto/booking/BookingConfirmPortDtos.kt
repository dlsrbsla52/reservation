package com.media.bus.iam.port.dto.booking

import java.math.BigDecimal
import java.time.LocalDate
import java.time.OffsetDateTime
import java.util.*

/** 부킹의 확정 정보(지금 그룹의 값과 그 부킹 줄의 값). 기간은 한국 날짜이고 양 끝을 포함한다. paymentType은 MONTHLY | LUMP_SUM, unitPriceSource는 MANUAL | STOP | GRADE */
data class BookingConfirmationInfo(
    val groupId: UUID,
    val contractTargetId: UUID,
    val contractTargetName: String,
    val bookingDate: LocalDate,
    val contractStartDate: LocalDate,
    val contractEndDate: LocalDate,
    val paymentType: String,
    val standardStopId: String,
    val arsNo: String?,
    val stopName: String,
    val grade: String,
    val unitPrice: BigDecimal,
    val unitPriceSource: String,
    val regionName: String?,
    val notes: BookingConfirmNotesInfo,
)

/** 확정 줄의 글자 칸 넷(시안, 관리보고일자, 교체, 비고). 각 500자 */
data class BookingConfirmNotesInfo(
    val creativeNote: String?,
    val reportNote: String?,
    val replacementNote: String?,
    val note: String?,
)

/** 확정과 미리 확인의 입력 (`PartnerBookingAdminPort` 입력). items는 bookingIds마다 하나이고 iam이 정류장 값과 요청 값을 합쳐 채운다 */
data class BookingConfirmCommand(
    val bookingIds: List<UUID>,
    val contractTargetId: UUID,
    val bookingDate: LocalDate,
    val contractStartDate: LocalDate,
    val contractEndDate: LocalDate,
    val paymentType: String,
    val items: List<BookingConfirmItemCommand>,
)

/** 부킹 한 건에 저장할 값. grade가 없으면 그 건은 R0015, unitPrice가 없으면 R0020이다. unitPriceSource는 MANUAL | STOP | GRADE */
data class BookingConfirmItemCommand(
    val bookingId: UUID,
    val standardStopId: String?,
    val arsNo: String?,
    val stopName: String?,
    val grade: String?,
    val unitPrice: BigDecimal?,
    val unitPriceSource: String?,
    val regionName: String?,
    val notes: BookingConfirmNotesInfo,
)

/** 확정 정보 수정의 입력 (`PartnerBookingAdminPort` 입력). 새 줄은 지금 줄을 복사하고 items의 단가와 지역만 덮는다 */
data class BookingConfirmUpdateCommand(
    val bookingIds: List<UUID>,
    val contractTargetId: UUID,
    val bookingDate: LocalDate,
    val contractStartDate: LocalDate,
    val contractEndDate: LocalDate,
    val paymentType: String,
    val items: List<BookingConfirmOverrideCommand>,
)

/** 확정 정보 수정에서 덮을 단가와 지역. null이면 지금 줄의 값을 둔다 */
data class BookingConfirmOverrideCommand(
    val bookingId: UUID,
    val unitPrice: BigDecimal?,
    val regionName: String?,
)

/** 확정 그룹의 값. 확정 정보 수정이 감사 로그의 앞 값으로 돌려준다 */
data class BookingConfirmGroupInfo(
    val groupId: UUID,
    val contractTargetId: UUID,
    val bookingDate: LocalDate,
    val contractStartDate: LocalDate,
    val contractEndDate: LocalDate,
    val paymentType: String,
)

/** 확정 기간과 겹친 계약. 계약자 이름은 iam이 memberId로 채우고 회원이 없으면 contractName을 쓴다. endDate는 종료 일시 1초 전의 한국 날짜다 */
data class BookingConfirmConflictInfo(
    val contractId: UUID,
    val memberId: UUID?,
    val contractName: String,
    val startDate: LocalDate,
    val endDate: LocalDate,
)

/** reservation이 확정하지 못한 부킹 한 건(R0017, R0006, R0015, R0020, R0008). conflicts는 R0008일 때만 있다 */
data class BookingConfirmFailureInfo(
    val bookingId: UUID,
    val stopName: String?,
    val errorCode: String,
    val message: String,
    val conflicts: List<BookingConfirmConflictInfo>,
)

/** 확정과 미리 확인의 결과. 요청 전체의 거절은 이 값이 아니라 예외다 */
sealed interface BookingConfirmOutcome {

    /** 모두 확정했다. 미리 확인이면 groupId가 null이다 */
    data class Confirmed(
        val groupId: UUID?,
    ) : BookingConfirmOutcome

    /** 하나라도 걸려 아무것도 저장하지 않았다. failures는 요청 순서다 */
    data class Rejected(
        val failures: List<BookingConfirmFailureInfo>,
    ) : BookingConfirmOutcome
}

/** 확정 정보 수정의 결과 */
sealed interface BookingConfirmUpdateOutcome {

    /** 새 그룹으로 옮겼다. previousGroups는 옮겨 온 부킹들이 있던 앞 그룹이다 */
    data class Updated(
        val groupId: UUID,
        val previousGroups: List<BookingConfirmGroupInfo>,
    ) : BookingConfirmUpdateOutcome

    /** 하나라도 걸려 아무것도 바꾸지 않았다. failures는 요청 순서다 */
    data class Rejected(
        val failures: List<BookingConfirmFailureInfo>,
    ) : BookingConfirmUpdateOutcome
}

/** 글자 칸 수정의 결과. changedFields는 값이 바뀐 칸 이름(creativeNote, reportNote, replacementNote, note)이고, confirmation은 reservation이 같은 트랜잭션에서 읽은 고친 뒤의 확정 정보다 */
data class BookingConfirmNotesChangeInfo(
    val bookingId: UUID,
    val groupId: UUID,
    val changedFields: List<String>,
    val confirmation: BookingConfirmationInfo,
)

/** 파트너 부킹 설정. defaultHoldDays가 null이면 만료 없음이고, 한 번도 저장하지 않았으면 updatedBy와 updatedAt도 null이다 */
data class PartnerBookingSettingInfo(
    val defaultHoldDays: Int?,
    val updatedBy: UUID?,
    val updatedAt: OffsetDateTime?,
)
