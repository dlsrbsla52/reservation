package com.media.bus.iam.partner.facade

import com.media.bus.iam.partner.dto.ConfirmPartnerBookingItem
import com.media.bus.iam.port.dto.booking.BookingConfirmFailureInfo
import com.media.bus.iam.port.dto.booking.BookingConfirmItemCommand
import com.media.bus.iam.port.dto.booking.BookingConfirmNotesInfo
import com.media.bus.iam.port.dto.stop.StopConfirmValueInfo
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import java.math.BigDecimal
import java.util.*

/** 확정할 부킹의 단가·출처·지역과 실패 합치기의 우선순위를 확인한다 */
@DisplayName("확정 항목 계산")
class BookingConfirmItemsTest {

    private val bookingId = UUID.randomUUID()

    @Test
    fun `요청 단가가 없으면 정류장 단가를 원 단위로 바꾸고 출처를 그대로 쓴다`() {
        val stopPrice = BookingConfirmItems.toCommand(bookingId, value(BigDecimal("1200.00"), "STOP"), null)
        val gradePrice = BookingConfirmItems.toCommand(bookingId, value(BigDecimal("1200.00"), "GRADE"), requested(null))

        assertThat(listOf(stopPrice, gradePrice).map { it.unitPrice to it.unitPriceSource })
            .containsExactly(BigDecimal("1200") to "STOP", BigDecimal("1200") to "GRADE")
    }

    @Test
    fun `요청 단가가 정류장 단가와 금액이 같으면 정류장 출처를 쓰고 다르면 MANUAL이다`() {
        val value = value(BigDecimal("1200.00"), "GRADE")

        val same = BookingConfirmItems.toCommand(bookingId, value, requested(BigDecimal("1200.0")))
        val different = BookingConfirmItems.toCommand(bookingId, value, requested(BigDecimal("1300")))

        assertThat(same.unitPrice to same.unitPriceSource).isEqualTo(BigDecimal("1200") to "GRADE")
        assertThat(different.unitPrice to different.unitPriceSource).isEqualTo(BigDecimal("1300") to "MANUAL")
    }

    @Test
    fun `정류장 단가가 없거나 원 미만이 남으면 단가와 출처가 없고 요청 단가가 있으면 MANUAL이다`() {
        val values = listOf(value(null, null), value(BigDecimal("1200.50"), "STOP"))

        val automatic = values.map { BookingConfirmItems.toCommand(bookingId, it, null) }
        val manual = values.map { BookingConfirmItems.toCommand(bookingId, it, requested(BigDecimal("1200"))) }

        assertThat(automatic.map { it.unitPrice to it.unitPriceSource }).containsOnly(null to null)
        assertThat(manual.map { it.unitPrice to it.unitPriceSource }).containsOnly(BigDecimal("1200") to "MANUAL")
    }

    @Test
    fun `지역은 정류장 값이 먼저이고 없으면 요청 값이다`() {
        val request = requested(null).copy(regionName = "요청 지역")
        val value = value(BigDecimal("1200"), "STOP")

        assertThat(BookingConfirmItems.toCommand(bookingId, value, request).regionName).isEqualTo("정류장 지역")
        assertThat(BookingConfirmItems.toCommand(bookingId, value.copy(regionName = null), request).regionName).isEqualTo("요청 지역")
        assertThat(BookingConfirmItems.toCommand(bookingId, value.copy(regionName = null), null).regionName).isNull()
    }

    @Test
    fun `정류장 값을 찾지 못하면 정류장 칸이 비고 요청 단가와 지역과 글자 칸만 남는다`() {
        val request = ConfirmPartnerBookingItem(bookingId, BigDecimal("1200"), "요청 지역", "시안", "보고", "교체", "비고")

        assertThat(BookingConfirmItems.toCommand(bookingId, null, request)).isEqualTo(
            BookingConfirmItemCommand(
                bookingId = bookingId,
                standardStopId = null,
                arsNo = null,
                stopName = null,
                grade = null,
                unitPrice = BigDecimal("1200"),
                unitPriceSource = "MANUAL",
                regionName = "요청 지역",
                notes = BookingConfirmNotesInfo("시안", "보고", "교체", "비고"),
            ),
        )
    }

    @Test
    fun `없음과 상태 실패는 거래 중지보다 먼저이고 나머지 실패는 거래 중지가 먼저다`() {
        val codes = listOf("R0017", "R0006", "R0015", "R0020", "R0008")
        val ids = codes.map { UUID.randomUUID() }
        val failures = ids.zip(codes, ::failure)
        val refusals = ids.associateWith { failure(it, "A0063") }

        val merged = BookingConfirmItems.mergeFailures(ids, failures, refusals)

        assertThat(merged.map { it.bookingId }).isEqualTo(ids)
        assertThat(merged.map { it.errorCode }).containsExactly("R0017", "R0006", "A0063", "A0063", "A0063")
    }

    @Test
    fun `한쪽에만 걸린 건은 그 결과를 쓰고 걸리지 않은 건은 빠지며 순서는 요청 순서다`() {
        val refused = UUID.randomUUID()
        val passed = UUID.randomUUID()
        val overlapped = UUID.randomUUID()
        val refusal = failure(refused, "A0063")
        val overlap = failure(overlapped, "R0008")

        val merged = BookingConfirmItems.mergeFailures(listOf(overlapped, passed, refused), listOf(overlap), mapOf(refused to refusal))

        assertThat(merged).containsExactly(overlap, refusal)
    }

    @Test
    fun `같은 부킹이 요청에 두 번 있어도 실패는 한 번만 나온다`() {
        val failure = failure(bookingId, "R0006")

        assertThat(BookingConfirmItems.mergeFailures(listOf(bookingId, bookingId), listOf(failure), emptyMap())).containsExactly(failure)
    }

    private fun value(unitPrice: BigDecimal?, source: String?) = StopConfirmValueInfo(
        stopId = UUID.randomUUID(),
        standardStopId = "100000001",
        arsNo = "01001",
        stopName = "테스트 정류장",
        grade = "S",
        regionName = "정류장 지역",
        unitPrice = unitPrice,
        unitPriceSource = source,
    )

    private fun requested(unitPrice: BigDecimal?) = ConfirmPartnerBookingItem(bookingId, unitPrice, null, null, null, null, null)

    private fun failure(id: UUID, code: String) = BookingConfirmFailureInfo(id, "테스트 정류장", code, "테스트 문구", emptyList())
}
