package com.media.bus.iam.partner.facade

import com.media.bus.iam.partner.dto.ConfirmPartnerBookingItem
import com.media.bus.iam.port.dto.booking.BookingConfirmFailureInfo
import com.media.bus.iam.port.dto.booking.BookingConfirmItemCommand
import com.media.bus.iam.port.dto.booking.BookingConfirmNotesInfo
import com.media.bus.iam.port.dto.stop.StopConfirmValueInfo
import java.math.BigDecimal
import java.util.*

/** 확정할 부킹마다 단가·출처·지역을 정하고, 건별 실패를 하나로 합치는 순수 계산 */
object BookingConfirmItems {

    private const val MANUAL = "MANUAL"

    private val AHEAD_OF_AGENCY = setOf("R0017", "R0006")

    /** 단가는 요청 값(MANUAL), 없거나 정류장 값과 금액이 같으면 정류장 값(STOP·GRADE)이다. 지역은 정류장 값, 없으면 요청 값이다 */
    fun toCommand(
        bookingId: UUID,
        value: StopConfirmValueInfo?,
        requested: ConfirmPartnerBookingItem?,
    ): BookingConfirmItemCommand {
        val autoPrice = value?.unitPrice?.let(::wholeWon)
        val manualPrice = requested?.unitPrice?.takeIf { autoPrice == null || it.compareTo(autoPrice) != 0 }

        return BookingConfirmItemCommand(
            bookingId = bookingId,
            standardStopId = value?.standardStopId,
            arsNo = value?.arsNo,
            stopName = value?.stopName,
            grade = value?.grade,
            unitPrice = manualPrice ?: autoPrice,
            unitPriceSource = if (manualPrice != null) MANUAL else autoPrice?.let { value?.unitPriceSource },
            regionName = value?.regionName ?: requested?.regionName,
            notes = BookingConfirmNotesInfo(requested?.creativeNote, requested?.reportNote, requested?.replacementNote, requested?.note),
        )
    }

    /** reservation의 건별 실패와 iam의 거래 중지를 요청 순서로 합친다. 한 건에 코드 하나이고 R0017 → R0006 → A0063 → 나머지 순서다 */
    fun mergeFailures(
        bookingIds: List<UUID>,
        reservationFailures: List<BookingConfirmFailureInfo>,
        agencyRefusals: Map<UUID, BookingConfirmFailureInfo>,
    ): List<BookingConfirmFailureInfo> {
        val failuresById = reservationFailures.associateBy { it.bookingId }

        return bookingIds.distinct().mapNotNull { id ->
            failuresById[id]?.takeIf { it.errorCode in AHEAD_OF_AGENCY } ?: agencyRefusals[id] ?: failuresById[id]
        }
    }

    /** 저장된 단가(소수 둘째 자리까지)의 뒤쪽 0을 떼어 원 단위로 넘긴다. 원 미만이 남으면 null이라 그 건은 단가 없음(R0020)이다 */
    private fun wholeWon(price: BigDecimal): BigDecimal? = price.stripTrailingZeros().takeIf { it.scale() <= 0 }?.setScale(0)
}
