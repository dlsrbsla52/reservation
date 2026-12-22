package com.media.bus.app.security

import com.media.bus.app.support.BOOKED_OK
import com.media.bus.app.support.BookingForm
import com.media.bus.app.support.LoggedIn
import com.media.bus.app.support.PartnerApiFixture
import com.media.bus.app.support.PartnerApiTestConfig
import com.media.bus.app.support.StopSpec
import com.media.bus.app.support.bookingDetail
import com.media.bus.app.support.bookingRow
import com.media.bus.app.support.bookingsOf
import com.media.bus.app.support.cancelBooking
import com.media.bus.app.support.checkStop
import com.media.bus.app.support.items
import com.media.bus.app.support.koreaToday
import com.media.bus.app.support.myBookings
import com.media.bus.app.support.names
import com.media.bus.app.support.newSearchToken
import com.media.bus.app.support.outcomes
import com.media.bus.app.support.partnerMe
import com.media.bus.app.support.prepareBookingTables
import com.media.bus.app.support.readyPartnerNamed
import com.media.bus.app.support.requestBookings
import com.media.bus.app.support.saveStops
import com.media.bus.app.support.saveZone
import com.media.bus.app.support.searchStops
import com.media.bus.app.support.statesOf
import com.media.bus.app.support.uuid
import com.media.bus.app.web.BusAppContextTest
import com.media.bus.reservation.reservation.entity.enums.ReservationStatus
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.context.annotation.Import
import tools.jackson.databind.JsonNode
import java.net.http.HttpResponse
import java.util.*

/** 부킹 신청 정보(병원명·개월 수·담당자)의 필수와 형식, 마지막 담당자, 회사 구분 없이 같은 동작을 실제 요청으로 확인한다 */
@BusAppContextTest
@Import(PartnerApiTestConfig::class)
@DisplayName("파트너 부킹 신청 정보")
class PartnerBookingFormSpecTest {

    @Autowired
    private lateinit var api: PartnerApiFixture

    private val token = newSearchToken()
    private val startDate = koreaToday().plusDays(30)

    @BeforeEach
    fun setUp() = api.prepareBookingTables()

    @Test
    fun `병원명과 개월 수와 담당자명과 연락처와 메일이 하나라도 빠지거나 null이거나 비었으면 400이고 부킹이 생기지 않으며 메모만 비우면 받는다`() {
        val agencyId = api.saveAgency()
        val partner = api.readyPartner(agencyId)
        val stop = api.inTransaction { saveStops(StopSpec("$token 신청 정보")) }.single()
        val missing = REQUIRED.map { name -> request(partner, stop.pk, form = without(name)) }
        val nulls = REQUIRED.map { name -> request(partner, stop.pk, ""","$name":null""", without(name)) }
        val blanks = TEXTS.flatMap { name -> listOf("", "   ").map { request(partner, stop.pk, ""","$name":"$it"""", without(name)) } }

        (missing + nulls + blanks).forEach { api.assertRejected(it, 400, VALIDATION_FAIL) }
        assertThat(api.inTransaction { bookingsOf(agencyId) }).isEmpty()

        val accepted = request(partner, stop.pk)

        api.assertSuccess(accepted)
        assertThat(api.outcomes(accepted)).containsExactly(stop.pk to BOOKED_OK)
        val saved = api.inTransaction { bookingsOf(agencyId) }.single()
        assertThat(saved.contractMonths).isEqualTo(FULL.contractMonths)
        assertThat(listOf(saved.advertiserName, saved.contactName, saved.contactPhone, saved.contactEmail))
            .containsExactly(FULL.advertiserName, FULL.contactName, FULL.contactPhone, FULL.contactEmail)
        assertThat(saved.memo).isNull()
    }

    @Test
    fun `개월 수는 1부터 60까지 받고 0과 61은 신청과 정류장 찾기와 정류장 확인 모두 400이다`() {
        val agencyId = api.saveAgency()
        val partner = api.readyPartner(agencyId)
        val stops = api.inTransaction { saveStops(StopSpec("$token 1개월"), StopSpec("$token 60개월")) }

        val rejected = listOf(0, 61).flatMap { months ->
            listOf(
                request(partner, stops[0].pk, form = FULL.copy(contractMonths = months)),
                api.searchStops(partner.headers, token, startDate, "&contractMonths=$months"),
                api.checkStop(partner.headers, stops[0].standardStopId, startDate, "&contractMonths=$months"),
            )
        }

        rejected.forEach { api.assertRejected(it, 400, VALIDATION_FAIL) }
        assertThat(api.inTransaction { bookingsOf(agencyId) }).isEmpty()

        val accepted = listOf(
            request(partner, stops[0].pk, form = FULL.copy(contractMonths = 1)),
            request(partner, stops[1].pk, form = FULL.copy(contractMonths = 60)),
        )
        val searches = listOf(1, 60).map { api.searchStops(partner.headers, token, startDate, "&contractMonths=$it") }
        val checks = listOf(1, 60).map { api.checkStop(partner.headers, stops[1].standardStopId, startDate, "&contractMonths=$it") }

        accepted.forEach { api.assertSuccess(it) }
        assertThat(accepted.map { api.outcomes(it).single().second }).containsOnly(BOOKED_OK)
        assertThat(api.inTransaction { bookingsOf(agencyId) }.associate { it.stopId to it.contractMonths })
            .containsExactlyInAnyOrderEntriesOf(mapOf(stops[0].pk to 1, stops[1].pk to 60))
        (searches + checks).forEach { api.assertSuccess(it) }
    }

    @Test
    fun `연락처는 숫자와 하이픈으로 9자부터 20자까지 받고 짧거나 길거나 숫자가 없거나 다른 글자가 섞이면 400이다`() {
        val agencyId = api.saveAgency()
        val partner = api.readyPartner(agencyId)
        val accepted = listOf("123456789", "010-1234-5678", "02-123-4567", "01234567890123456789")
        val rejected =
            listOf("12345678", "012345678901234567890", "---------", "010 1234 5678", "010.1234.5678", "+82-10-1234-5678", "010-1234-567a")
        val stops = api.inTransaction { saveStops(*accepted.indices.map { StopSpec("$token 연락처 $it") }.toTypedArray()) }

        val rejectedResponses = rejected.map { request(partner, stops[0].pk, form = FULL.copy(contactPhone = it)) }

        rejectedResponses.forEach { api.assertRejected(it, 400, VALIDATION_FAIL) }
        assertThat(api.inTransaction { bookingsOf(agencyId) }).isEmpty()

        val acceptedResponses = accepted.zip(stops).map { (phone, stop) -> request(partner, stop.pk, form = FULL.copy(contactPhone = phone)) }

        acceptedResponses.forEach { api.assertSuccess(it) }
        assertThat(api.inTransaction { bookingsOf(agencyId) }.associate { it.stopId to it.contactPhone })
            .containsExactlyInAnyOrderEntriesOf(stops.map { it.pk }.zip(accepted).toMap())
    }

    @Test
    fun `메일 형식이 틀리면 400이다`() {
        val agencyId = api.saveAgency()
        val partner = api.readyPartner(agencyId)
        val stop = api.inTransaction { saveStops(StopSpec("$token 메일")) }.single()

        val rejected = listOf("not-an-email", "@example.com", "contact@", "con tact@example.com")
            .map { request(partner, stop.pk, form = FULL.copy(contactEmail = it)) }

        rejected.forEach { api.assertRejected(it, 400, VALIDATION_FAIL) }
        assertThat(api.inTransaction { bookingsOf(agencyId) }).isEmpty()
        api.assertSuccess(request(partner, stop.pk, form = FULL.copy(contactEmail = "contact.name@example.com")))
    }

    @Test
    fun `병원명과 담당자명과 메일은 길이 한도까지 받고 넘으면 400이다`() {
        val agencyId = api.saveAgency()
        val partner = api.readyPartner(agencyId)
        val stops = api.inTransaction { saveStops(StopSpec("$token 길이 한도"), StopSpec("$token 길이 넘음")) }
        val longest = FULL.copy(advertiserName = "병".repeat(100), contactName = "담".repeat(50), contactEmail = email(100))

        val rejected = listOf(
            FULL.copy(advertiserName = "병".repeat(101)),
            FULL.copy(contactName = "담".repeat(51)),
            FULL.copy(contactEmail = email(101)),
        ).map { request(partner, stops[1].pk, form = it) }
        val accepted = request(partner, stops[0].pk, form = longest)

        rejected.forEach { api.assertRejected(it, 400, VALIDATION_FAIL) }
        api.assertSuccess(accepted)
        val saved = api.inTransaction { bookingsOf(agencyId) }.single()
        assertThat(saved.stopId).isEqualTo(stops[0].pk)
        assertThat(listOf(saved.advertiserName, saved.contactName, saved.contactEmail))
            .containsExactly(longest.advertiserName, longest.contactName, longest.contactEmail)
    }

    @Test
    fun `내 정보의 lastContact는 내가 마지막 신청에 쓴 담당자이고 동료나 다른 회사의 담당자는 나오지 않는다`() {
        val agencyId = api.saveAgency()
        val partner = api.readyPartner(agencyId)
        val colleague = api.readyPartnerNamed(agencyId, "테스트동료")
        val newcomer = api.readyPartnerNamed(agencyId, "테스트신입")
        val other = api.readyPartner(api.saveAgency())
        val stops = api.inTransaction { saveStops(*(1..4).map { StopSpec("$token 담당자 $it") }.toTypedArray()) }
        val first = contactForm("첫담당", "010-1000-0001", "first@example.com")
        val last = contactForm("나중담당", "010-1000-0002", "last@example.com")
        val colleagues = contactForm("동료담당", "010-1000-0003", "colleague@example.com")
        val others = contactForm("다른담당", "010-1000-0004", "other@example.com")

        val before = api.partnerMe(partner.headers)
        api.assertSuccess(before)
        assertThat(api.data(before).has("lastContact")).isFalse()

        api.assertSuccess(request(partner, stops[0].pk, form = first))
        api.assertSuccess(request(partner, stops[1].pk, form = last))
        api.assertSuccess(request(colleague, stops[2].pk, form = colleagues))
        api.assertSuccess(request(other, stops[3].pk, form = others))

        val mes = listOf(partner, colleague, newcomer, other).map { api.partnerMe(it.headers) }

        mes.forEach { api.assertSuccess(it) }
        val contacts = mes.map { api.data(it).get("lastContact") }
        contacts.filterNotNull().forEach { assertThat(it.names()).containsExactlyInAnyOrder("contactName", "contactPhone", "contactEmail") }
        assertThat(contacts.map { node -> node?.let { contactOf(it) } }).containsExactly(
            contactOf(last),
            contactOf(colleagues),
            null,
            contactOf(others),
        )
        assertThat(mes[0].body()).doesNotContain(*(contactOf(first) + contactOf(colleagues) + contactOf(others)).toTypedArray())
        assertThat(mes[2].body()).doesNotContain(*(contactOf(last) + contactOf(colleagues)).toTypedArray())
    }

    @Test
    fun `구역이 없는 일반 대행사 계정도 파트너사 계정과 똑같이 다른 회사 구역의 정류장을 확인하고 찾고 신청하고 보고 취소한다`() {
        val partnerAgencyId = api.saveAgency()
        val generalAgencyId = api.saveAgency()
        api.saveZone("PARTNER", partnerAgencyId, PARTNER_REGION)
        val partner = api.readyPartner(partnerAgencyId)
        val general = api.readyPartner(generalAgencyId)
        val stops = api.inTransaction {
            saveStops(
                StopSpec("$token 파트너사 구역 1", region = PARTNER_REGION),
                StopSpec("$token 구역 없음 1", region = NO_ZONE_REGION),
                StopSpec("$token 파트너사 구역 2", region = PARTNER_REGION),
                StopSpec("$token 구역 없음 2", region = NO_ZONE_REGION),
            )
        }
        val accounts = listOf(partner, general)
        val owned = listOf(stops.take(2), stops.drop(2))

        accounts.forEach { account ->
            val checks = stops.map { api.checkStop(account.headers, it.standardStopId, startDate) }
            checks.forEach { api.assertSuccess(it) }
            assertThat(checks.map { api.data(it).toList().single().path("state").asString() }).containsOnly(AVAILABLE)
            assertThat(api.statesOf(api.searchStops(account.headers, token, startDate))).containsExactlyInAnyOrderEntriesOf(
                stops.associate { it.pk to AVAILABLE },
            )
        }

        val created = accounts.zip(owned).map { (account, mine) -> request(account, mine.map { it.pk }) }

        created.zip(owned).forEach { (response, mine) ->
            api.assertSuccess(response)
            assertThat(api.outcomes(response)).containsExactlyElementsOf(mine.map { it.pk to BOOKED_OK })
        }
        accounts.zip(owned).forEach { (account, mine) ->
            val others = stops - mine.toSet()
            assertThat(api.statesOf(api.searchStops(account.headers, token, startDate))).containsExactlyInAnyOrderEntriesOf(
                mine.associate { it.pk to OURS } + others.associate { it.pk to BOOKED },
            )
            val me = api.data(api.partnerMe(account.headers))
            assertThat(me.path("bookingLimit").asInt() to me.path("bookingCount").asLong()).isEqualTo(BOOKING_LIMIT to 2L)
            assertThat(contactOf(me.path("lastContact"))).containsExactlyElementsOf(contactOf(FULL))
            val list = api.myBookings(account.headers)
            assertThat(api.items(list).map { it.uuid("stopId") }).containsExactlyInAnyOrderElementsOf(mine.map { it.pk })
        }
        accounts.forEach { account ->
            val bookingId = api.items(api.myBookings(account.headers)).first().uuid("bookingId")
            api.assertSuccess(api.bookingDetail(account.headers, bookingId))
            api.assertSuccess(api.cancelBooking(account.headers, bookingId))
            assertThat(api.inTransaction { bookingRow(bookingId).status }).isEqualTo(ReservationStatus.CANCELLED)
        }
        assertThat(api.inTransaction { bookingsOf(generalAgencyId) }.map { it.stopId }).containsExactlyInAnyOrder(stops[2].pk, stops[3].pk)
    }

    private fun request(
        account: LoggedIn,
        stopId: UUID,
        extraFields: String = "",
        form: BookingForm = FULL,
    ): HttpResponse<String> = request(account, listOf(stopId), extraFields, form)

    private fun request(
        account: LoggedIn,
        stopIds: List<UUID>,
        extraFields: String = "",
        form: BookingForm = FULL,
    ): HttpResponse<String> = api.requestBookings(account.headers, stopIds, startDate, extraFields, form)

    /** 필수 칸 하나를 뺀 신청 정보 */
    private fun without(name: String): BookingForm = when (name) {
        "contractMonths" -> FULL.copy(contractMonths = null)
        "advertiserName" -> FULL.copy(advertiserName = null)
        "contactName" -> FULL.copy(contactName = null)
        "contactPhone" -> FULL.copy(contactPhone = null)
        else -> FULL.copy(contactEmail = null)
    }

    private fun contactForm(
        name: String,
        phone: String,
        email: String,
    ): BookingForm =
        FULL.copy(contactName = name, contactPhone = phone, contactEmail = email)

    private fun contactOf(form: BookingForm): List<String> = listOfNotNull(form.contactName, form.contactPhone, form.contactEmail)

    private fun contactOf(node: JsonNode): List<String> = listOf("contactName", "contactPhone", "contactEmail").map { node.path(it).asString() }

    /** 형식이 맞는 [length]자 메일. 앞부분은 64자다 */
    private fun email(length: Int): String = "m".repeat(64) + "@" + "d".repeat(length - 69) + ".com"

    private companion object {

        const val AVAILABLE = "AVAILABLE"
        const val BOOKED = "BOOKED"
        const val OURS = "OURS"
        const val VALIDATION_FAIL = "00260"
        const val BOOKING_LIMIT = 200
        const val PARTNER_REGION = "41110"
        const val NO_ZONE_REGION = "11140"
        val FULL = BookingForm(
            contractMonths = 3,
            advertiserName = "테스트병원",
            contactName = "테스트담당자",
            contactPhone = "010-9999-0000",
            contactEmail = "form@example.com",
        )
        val REQUIRED = listOf("contractMonths", "advertiserName", "contactName", "contactPhone", "contactEmail")
        val TEXTS = REQUIRED.drop(1)
    }
}
