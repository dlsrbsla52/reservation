package com.media.bus.app.security

import com.media.bus.app.support.BOOKED_OK
import com.media.bus.app.support.BookingForm
import com.media.bus.app.support.PartnerApiFixture
import com.media.bus.app.support.PartnerApiTestConfig
import com.media.bus.app.support.StopSpec
import com.media.bus.app.support.bookingsOf
import com.media.bus.app.support.koreaToday
import com.media.bus.app.support.newSearchToken
import com.media.bus.app.support.outcomes
import com.media.bus.app.support.prepareBookingTables
import com.media.bus.app.support.requestBookings
import com.media.bus.app.support.saveStops
import com.media.bus.app.web.BusAppContextTest
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.context.annotation.Import
import java.util.*

/** 신청 본문의 stopContractMonths가 저장까지 전달되는지와 잘못된 값의 거절을 실제 요청으로 확인한다 */
@BusAppContextTest
@Import(PartnerApiTestConfig::class)
@DisplayName("파트너 부킹 신청 API의 정류장별 계약 개월 수")
class PartnerBookingStopMonthsApiSpecTest {

    @Autowired
    private lateinit var api: PartnerApiFixture

    private val token = newSearchToken()
    private val startDate = koreaToday().plusDays(30)

    @BeforeEach
    fun setUp() = api.prepareBookingTables()

    private fun saveTwoStops(): List<UUID> =
        api.inTransaction { saveStops(StopSpec("$token 정류장 1"), StopSpec("$token 정류장 2")) }.map { it.pk }

    /** 본문에 덧붙일 stopContractMonths 칸. 값은 JSON 그대로 넣는다 */
    private fun stopMonths(vararg months: Pair<UUID, String>): String =
        months.joinToString(prefix = ",\"stopContractMonths\":{", postfix = "}") { (stopId, value) -> "\"$stopId\":$value" }

    private fun savedMonthsOf(agencyId: UUID): Map<UUID, Int?> =
        api.inTransaction { bookingsOf(agencyId) }.associate { it.stopId to it.contractMonths }

    @Test
    fun `정류장별 개월 수를 보내면 그 정류장은 자기 값으로 나머지는 공통 값으로 저장된다`() {
        val agencyId = api.saveAgency()
        val partner = api.readyPartner(agencyId)
        val (own, common) = saveTwoStops()

        val response = api.requestBookings(
            partner.headers,
            listOf(own, common),
            startDate,
            extraFields = stopMonths(own to "6"),
            form = BookingForm(contractMonths = 3),
        )

        api.assertSuccess(response)
        assertThat(api.outcomes(response)).containsExactly(own to BOOKED_OK, common to BOOKED_OK)
        assertThat(savedMonthsOf(agencyId)).isEqualTo(mapOf(own to 6, common to 3))
    }

    @Test
    fun `stopContractMonths 칸이 없는 요청은 모두 공통 개월 수로 저장된다`() {
        val agencyId = api.saveAgency()
        val partner = api.readyPartner(agencyId)
        val stopIds = saveTwoStops()

        val response = api.requestBookings(partner.headers, stopIds, startDate, form = BookingForm(contractMonths = 5))

        api.assertSuccess(response)
        assertThat(api.outcomes(response)).containsExactlyElementsOf(stopIds.map { it to BOOKED_OK })
        assertThat(savedMonthsOf(agencyId)).isEqualTo(stopIds.associateWith { 5 })
    }

    @ParameterizedTest
    @ValueSource(strings = ["null", "0", "61"])
    fun `정류장별 개월 수가 하나라도 null이나 0이나 61이면 400이고 부킹이 생기지 않는다`(value: String) {
        val agencyId = api.saveAgency()
        val partner = api.readyPartner(agencyId)
        val stopIds = saveTwoStops()

        val response = api.requestBookings(
            partner.headers,
            stopIds,
            startDate,
            extraFields = stopMonths(stopIds[0] to "6", stopIds[1] to value),
        )

        api.assertRejected(response, 400, VALIDATION_FAIL)
        assertThat(savedMonthsOf(agencyId)).isEmpty()
    }

    @Test
    fun `stopIds에 없는 정류장의 개월 수가 있으면 400이고 부킹이 생기지 않는다`() {
        val agencyId = api.saveAgency()
        val partner = api.readyPartner(agencyId)
        val (requested, stranger) = saveTwoStops()

        val response = api.requestBookings(
            partner.headers,
            listOf(requested),
            startDate,
            extraFields = stopMonths(requested to "6", stranger to "6"),
        )

        api.assertRejected(response, 400, VALIDATION_FAIL)
        assertThat(savedMonthsOf(agencyId)).isEmpty()
    }

    private companion object {

        const val VALIDATION_FAIL = "00260"
    }
}
