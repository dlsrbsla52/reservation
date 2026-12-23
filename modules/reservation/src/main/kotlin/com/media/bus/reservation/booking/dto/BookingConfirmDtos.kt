package com.media.bus.reservation.booking.dto

import com.media.bus.reservation.booking.entity.enums.UnitPriceSource
import com.media.bus.reservation.contract.pricing.PaymentPlan
import jakarta.validation.Valid
import jakarta.validation.constraints.Digits
import jakarta.validation.constraints.Positive
import jakarta.validation.constraints.Size
import java.math.BigDecimal
import java.time.LocalDate
import java.time.OffsetDateTime
import java.util.*

/** 확정과 미리 확인의 입력. 기간은 한국 날짜이고 양 끝을 포함한다. 시작일은 지난 날이어도 된다. items는 bookingIds마다 하나이고 iam이 채운다 */
data class ConfirmBookingsCommand(
    val bookingIds: List<UUID>,
    val contractTargetId: UUID,
    val bookingDate: LocalDate,
    val contractStartDate: LocalDate,
    val contractEndDate: LocalDate,
    val paymentType: PaymentPlan,
    val items: List<ConfirmItemCommand>,
)

/** 부킹 한 건에 저장할 값. 정류장 값은 iam이 확정 직전에 읽은 값이다. grade가 없으면 R0015, unitPrice가 없으면 R0020이다 */
data class ConfirmItemCommand(
    val bookingId: UUID,
    val standardStopId: String?,
    val arsNo: String?,
    val stopName: String?,
    val grade: String?,
    @field:Positive
    @field:Digits(integer = 13, fraction = 0)
    val unitPrice: BigDecimal?,
    val unitPriceSource: UnitPriceSource?,
    @field:Size(max = 100)
    val regionName: String?,
    @field:Valid
    val notes: ConfirmNotes,
)

/** 확정 줄의 글자 칸 넷(시안, 관리보고일자, 교체, 비고). 각 500자 */
data class ConfirmNotes(
    @field:Size(max = 500)
    val creativeNote: String?,
    @field:Size(max = 500)
    val reportNote: String?,
    @field:Size(max = 500)
    val replacementNote: String?,
    @field:Size(max = 500)
    val note: String?,
)

/** 확정 정보 수정의 입력. 새 줄은 지금 줄의 값을 복사하고 items에 있는 단가와 지역만 덮는다. 시작일은 지난 날이어도 된다 */
data class UpdateConfirmCommand(
    val bookingIds: List<UUID>,
    val contractTargetId: UUID,
    val bookingDate: LocalDate,
    val contractStartDate: LocalDate,
    val contractEndDate: LocalDate,
    val paymentType: PaymentPlan,
    val items: List<ConfirmOverrideCommand>,
)

/** 확정 정보 수정에서 덮을 단가와 지역. null이면 지금 줄의 값을 둔다. 지금 줄과 다른 단가를 넣으면 출처는 MANUAL이고, 같으면 지금 출처를 둔다 */
data class ConfirmOverrideCommand(
    val bookingId: UUID,
    @field:Positive
    @field:Digits(integer = 13, fraction = 0)
    val unitPrice: BigDecimal?,
    @field:Size(max = 100)
    val regionName: String?,
)

/** 확정 그룹의 값. 확정 정보 수정이 감사 로그의 앞 값으로 돌려준다 */
data class BookingConfirmGroupView(
    val groupId: UUID,
    val contractTargetId: UUID,
    val bookingDate: LocalDate,
    val contractStartDate: LocalDate,
    val contractEndDate: LocalDate,
    val paymentType: PaymentPlan,
)

/** 부킹의 확정 정보. 지금 그룹의 값과 그 부킹 줄의 값이다 */
data class BookingConfirmationView(
    val groupId: UUID,
    val contractTargetId: UUID,
    val contractTargetName: String,
    val bookingDate: LocalDate,
    val contractStartDate: LocalDate,
    val contractEndDate: LocalDate,
    val paymentType: PaymentPlan,
    val standardStopId: String,
    val arsNo: String?,
    val stopName: String,
    val grade: String,
    val unitPrice: BigDecimal,
    val unitPriceSource: UnitPriceSource,
    val regionName: String?,
    val notes: ConfirmNotes,
)

/** 확정 기간과 겹친 계약. 계약자 이름은 iam이 memberId로 채우고 회원이 없으면 contractName을 쓴다. endDate는 종료 일시 1초 전의 한국 날짜다 */
data class ConfirmConflict(
    val contractId: UUID,
    val memberId: UUID?,
    val contractName: String,
    val startDate: LocalDate,
    val endDate: LocalDate,
)

/** 확정하지 못한 부킹 한 건. 코드는 하나만 준다(R0017 → R0006 → R0015 → R0020 → R0008). conflicts는 R0008일 때만 채운다 */
data class ConfirmFailure(
    val bookingId: UUID,
    val stopName: String?,
    val errorCode: String,
    val message: String,
    val conflicts: List<ConfirmConflict>,
)

/** 확정과 미리 확인의 결과. 요청 전체를 거절할 때는 이 값이 아니라 BusinessException이다 */
sealed interface ConfirmResult {

    /** 모두 확정했다. 미리 확인이면 groupId가 null이다 */
    data class Confirmed(
        val groupId: UUID?,
    ) : ConfirmResult

    /** 하나라도 걸려 아무것도 저장하지 않았다. failures는 요청 순서다 */
    data class Rejected(
        val failures: List<ConfirmFailure>,
    ) : ConfirmResult
}

/** 확정 정보 수정의 결과 */
sealed interface ConfirmUpdateResult {

    /** 새 그룹으로 옮겼다. previousGroups는 옮겨 온 부킹들이 있던 앞 그룹이다(감사 로그의 앞 값) */
    data class Updated(
        val groupId: UUID,
        val previousGroups: List<BookingConfirmGroupView>,
    ) : ConfirmUpdateResult

    /** 하나라도 걸려 아무것도 바꾸지 않았다. failures는 요청 순서다 */
    data class Rejected(
        val failures: List<ConfirmFailure>,
    ) : ConfirmUpdateResult
}

/** 글자 칸 수정의 결과. changedFields는 값이 바뀐 칸 이름(creativeNote, reportNote, replacementNote, note)이다 */
data class ConfirmNotesChange(
    val bookingId: UUID,
    val groupId: UUID,
    val changedFields: List<String>,
)

/** 글자 칸 수정의 결과와 고친 뒤의 확정 정보. 같은 트랜잭션에서 읽어, 응답 전에 다른 관리자가 되돌려도 고친 값을 준다 */
data class ConfirmNotesUpdate(
    val change: ConfirmNotesChange,
    val confirmation: BookingConfirmationView,
)

/** 직원이 마지막 신청에 쓴 담당자 */
data class BookingContactView(
    val contactName: String,
    val contactPhone: String,
    val contactEmail: String,
)

/** 파트너 부킹 설정. defaultHoldDays가 null이면 만료 없음이고, 한 번도 저장하지 않았으면 updatedBy와 updatedAt도 null이다 */
data class PartnerBookingSettingView(
    val defaultHoldDays: Int?,
    val updatedBy: UUID?,
    val updatedAt: OffsetDateTime?,
)
