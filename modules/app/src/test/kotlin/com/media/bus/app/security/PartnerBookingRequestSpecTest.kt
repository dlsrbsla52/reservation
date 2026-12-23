package com.media.bus.app.security

import com.media.bus.app.support.BOOKED_OK
import com.media.bus.app.support.BookingForm
import com.media.bus.app.support.PartnerApiFixture
import com.media.bus.app.support.PartnerApiTestConfig
import com.media.bus.app.support.PartnerPortCreateHook
import com.media.bus.app.support.StopSpec
import com.media.bus.app.support.bookingBoard
import com.media.bus.app.support.bookingRow
import com.media.bus.app.support.bookingsOf
import com.media.bus.app.support.bookingsOn
import com.media.bus.app.support.insertContract
import com.media.bus.app.support.insertMemberReservation
import com.media.bus.app.support.insertPartnerBooking
import com.media.bus.app.support.items
import com.media.bus.app.support.koreaToday
import com.media.bus.app.support.myBookings
import com.media.bus.app.support.names
import com.media.bus.app.support.newSearchToken
import com.media.bus.app.support.outcomes
import com.media.bus.app.support.prepareBookingTables
import com.media.bus.app.support.requestBookings
import com.media.bus.app.support.saveStops
import com.media.bus.app.support.saveZone
import com.media.bus.app.support.searchStops
import com.media.bus.app.support.startInKorea
import com.media.bus.app.support.statesOf
import com.media.bus.app.support.uuid
import com.media.bus.app.support.whileFull
import com.media.bus.app.web.BusAppContextTest
import com.media.bus.common.configuration.BulkheadProperties
import com.media.bus.reservation.contract.entity.enums.ContractStatus
import com.media.bus.reservation.reservation.entity.enums.ReservationStatus
import io.github.resilience4j.bulkhead.BulkheadRegistry
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.context.annotation.Import
import java.net.http.HttpResponse
import java.time.LocalDate
import java.time.Month
import java.util.*

/** 파트너의 정류장 검색 상태, 부킹 신청의 정류장별 결과와 기간 규칙, 입력 검증을 실제 요청으로 확인한다. 구역은 신청을 막지 않는다 */
@BusAppContextTest
@Import(PartnerApiTestConfig::class, PartnerPortCreateHook::class)
@DisplayName("파트너 정류장 검색과 부킹 신청")
class PartnerBookingRequestSpecTest {

    @Autowired
    private lateinit var api: PartnerApiFixture

    @Autowired
    private lateinit var hook: PartnerPortCreateHook

    @Autowired
    private lateinit var bulkheadRegistry: BulkheadRegistry

    @Autowired
    private lateinit var bulkheadProperties: BulkheadProperties

    private val token = newSearchToken()
    private val today = koreaToday()
    private val startDate = today.plusDays(30)

    @BeforeEach
    fun setUp() = api.prepareBookingTables()

    @AfterEach
    fun releaseHook() {
        hook.around = null
    }

    @Test
    fun `다른 회사나 회원이 잡은 정류장은 검색에서 BOOKED이고 신청하면 그 정류장만 R0016이다`() {
        val agencyId = api.saveAgency()
        val otherAgencyId = api.saveAgency()
        val partner = api.readyPartner(agencyId)
        val stops = api.inTransaction {
            saveStops(
                StopSpec("$token 다른 회사 신청"),
                StopSpec("$token 다른 회사 가부킹 완료"),
                StopSpec("$token 회원 예약"),
                StopSpec("$token 비어 있음"),
                StopSpec("$token 다른 회사 확정"),
            )
        }
        val taken = api.inTransaction {
            listOf(
                insertPartnerBooking(otherAgencyId, stops[0]).id,
                insertPartnerBooking(otherAgencyId, stops[1], ReservationStatus.APPROVED).id,
                insertMemberReservation(stops[2]),
                insertPartnerBooking(otherAgencyId, stops[4], ReservationStatus.CONFIRMED).id,
            )
        }

        val search = api.searchStops(partner.headers, token, startDate)
        val created = api.requestBookings(partner.headers, stops.map { it.pk }, startDate)

        api.assertSuccess(search)
        assertThat(api.statesOf(search)).containsExactlyInAnyOrderEntriesOf(
            mapOf(
                stops[0].pk to BOOKED,
                stops[1].pk to BOOKED,
                stops[2].pk to BOOKED,
                stops[3].pk to AVAILABLE,
                stops[4].pk to BOOKED,
            ),
        )
        assertThat(api.items(search).filter { it.has("ourBooking") }).isEmpty()
        api.assertSuccess(created)
        assertThat(api.outcomes(created)).containsExactly(
            stops[0].pk to ALREADY_BOOKED,
            stops[1].pk to ALREADY_BOOKED,
            stops[2].pk to ALREADY_BOOKED,
            stops[3].pk to BOOKED_OK,
            stops[4].pk to ALREADY_BOOKED,
        )
        assertThat(api.inTransaction { taken.map { bookingRow(it).status } }).containsExactly(
            ReservationStatus.PENDING,
            ReservationStatus.APPROVED,
            ReservationStatus.PENDING,
            ReservationStatus.CONFIRMED,
        )
        assertThat(api.inTransaction { bookingsOf(agencyId) }.map { it.stopId }).containsExactly(stops[3].pk)
    }

    @Test
    fun `개월 수 없이 검색하면 희망 시작일 뒤에 끝나는 계약이 있는 정류장은 아직 시작하지 않았어도 BOOKED이고 그 계약이 신청 기간과 겹치면 R0016이다`() {
        val agencyId = api.saveAgency()
        val partner = api.readyPartner(agencyId)
        val stops = api.inTransaction {
            saveStops(
                StopSpec("$token 진행 중 계약"),
                StopSpec("$token 나중에 시작하는 계약"),
                StopSpec("$token 1초 뒤에 끝나는 계약"),
                StopSpec("$token 희망 시작일 0시에 끝나는 계약"),
            )
        }
        val start = startDate.startInKorea()
        api.inTransaction {
            insertContract(stops[0], today.minusDays(10).startInKorea(), start.plusDays(30))
            insertContract(stops[1], start.plusDays(10), start.plusDays(100), ContractStatus.PENDING)
            insertContract(stops[2], today.minusDays(60).startInKorea(), start.plusSeconds(1))
            insertContract(stops[3], today.minusDays(60).startInKorea(), start)
        }

        val search = api.searchStops(partner.headers, token, startDate)
        val laterSearch = api.searchStops(partner.headers, token, startDate.plusDays(100))
        val created = api.requestBookings(partner.headers, stops.map { it.pk }, startDate)

        api.assertSuccess(search)
        assertThat(api.statesOf(search)).containsExactlyInAnyOrderEntriesOf(
            mapOf(stops[0].pk to BOOKED, stops[1].pk to BOOKED, stops[2].pk to BOOKED, stops[3].pk to AVAILABLE),
        )
        api.assertSuccess(laterSearch)
        assertThat(api.statesOf(laterSearch)).containsExactlyInAnyOrderEntriesOf(stops.associate { it.pk to AVAILABLE })
        api.assertSuccess(created)
        assertThat(api.outcomes(created)).containsExactly(
            stops[0].pk to ALREADY_BOOKED,
            stops[1].pk to ALREADY_BOOKED,
            stops[2].pk to ALREADY_BOOKED,
            stops[3].pk to BOOKED_OK,
        )
    }

    @Test
    fun `신청과 개월 수를 준 검색은 시작일 0시부터 개월 수 뒤 0시 앞까지와 겹치는 계약만 막고 양 끝에 닿는 계약은 막지 않는다`() {
        val agencyId = api.saveAgency()
        val partner = api.readyPartner(agencyId)
        val stops = api.inTransaction {
            saveStops(
                StopSpec("$token 진행 중 계약"),
                StopSpec("$token 기간 끝 1초 앞에 시작하는 계약"),
                StopSpec("$token 기간 끝 0시에 시작하는 계약"),
                StopSpec("$token 시작일 0시 1초 뒤에 끝나는 계약"),
                StopSpec("$token 시작일 0시에 끝나는 계약"),
                StopSpec("$token 기간 뒤에 시작하는 계약"),
            )
        }
        val start = startDate.startInKorea()
        val end = startDate.plusMonths(MONTHS.toLong()).startInKorea()
        api.inTransaction {
            insertContract(stops[0], today.minusDays(10).startInKorea(), start.plusDays(30))
            insertContract(stops[1], end.minusSeconds(1), end.plusDays(100), ContractStatus.PENDING)
            insertContract(stops[2], end, end.plusDays(100))
            insertContract(stops[3], today.minusDays(60).startInKorea(), start.plusSeconds(1))
            insertContract(stops[4], today.minusDays(60).startInKorea(), start)
            insertContract(stops[5], end.plusDays(10), end.plusDays(100), ContractStatus.PENDING)
        }
        val blocked = setOf(0, 1, 3)

        val search = api.searchStops(partner.headers, token, startDate, "&contractMonths=$MONTHS")
        val created = api.requestBookings(partner.headers, stops.map { it.pk }, startDate, form = BookingForm(contractMonths = MONTHS))

        api.assertSuccess(search)
        assertThat(api.statesOf(search)).containsExactlyInAnyOrderEntriesOf(
            stops.withIndex().associate { (index, stop) -> stop.pk to if (index in blocked) BOOKED else AVAILABLE },
        )
        api.assertSuccess(created)
        assertThat(api.outcomes(created)).containsExactlyElementsOf(
            stops.withIndex().map { (index, stop) -> stop.pk to if (index in blocked) ALREADY_BOOKED else BOOKED_OK },
        )
        assertThat(api.inTransaction { bookingsOf(agencyId) }.map { it.stopId })
            .containsExactlyInAnyOrder(stops[2].pk, stops[4].pk, stops[5].pk)
    }

    @Test
    fun `1월 31일부터 1개월이면 기간 끝은 2월 말일 0시라 그때 시작하는 계약은 막지 않고 1초 앞에 시작하는 계약은 막는다`() {
        val agencyId = api.saveAgency()
        val partner = api.readyPartner(agencyId)
        val january31 = LocalDate.of(today.year, 1, 31).let { if (it.isBefore(today)) it.plusYears(1) else it }
        val endOfFebruary = january31.plusMonths(1)
        val stops = api.inTransaction { saveStops(StopSpec("$token 2월 말일 0시에 시작"), StopSpec("$token 2월 말일 0시 1초 앞에 시작")) }
        api.inTransaction {
            insertContract(stops[0], endOfFebruary.startInKorea(), endOfFebruary.plusDays(90).startInKorea())
            insertContract(stops[1], endOfFebruary.startInKorea().minusSeconds(1), endOfFebruary.plusDays(90).startInKorea())
        }

        val search = api.searchStops(partner.headers, token, january31, "&contractMonths=1")
        val created = api.requestBookings(partner.headers, stops.map { it.pk }, january31, form = BookingForm(contractMonths = 1))

        assertThat(endOfFebruary.month to endOfFebruary.plusDays(1).dayOfMonth).isEqualTo(Month.FEBRUARY to 1)
        api.assertSuccess(search)
        assertThat(api.statesOf(search)).containsExactlyInAnyOrderEntriesOf(mapOf(stops[0].pk to AVAILABLE, stops[1].pk to BOOKED))
        api.assertSuccess(created)
        assertThat(api.outcomes(created)).containsExactly(stops[0].pk to BOOKED_OK, stops[1].pk to ALREADY_BOOKED)
        assertThat(api.inTransaction { bookingsOf(agencyId) }.single().contractMonths).isEqualTo(1)
    }

    @Test
    fun `다른 회사 구역과 구역이 없는 지역의 정류장도 검색에서 AVAILABLE이고 신청되며 응답에 OUT_OF_ZONE과 A0057이 없다`() {
        val agencyId = api.saveAgency()
        val otherAgencyId = api.saveAgency()
        val partner = api.readyPartner(agencyId)
        val other = api.readyPartner(otherAgencyId)
        api.saveZone("PARTNER", agencyId, OUR_REGION)
        api.saveZone("PARTNER", otherAgencyId, OTHER_REGION)
        val stops = api.inTransaction {
            saveStops(
                StopSpec("$token 우리 구역", region = OUR_REGION),
                StopSpec("$token 다른 회사 구역", region = OTHER_REGION),
                StopSpec("$token 구역 없음", region = NO_ZONE_REGION),
                StopSpec("$token 지역 확인 전"),
            )
        }

        val ourSearch = api.searchStops(partner.headers, token, startDate)
        val otherSearch = api.searchStops(other.headers, token, startDate)
        val created = api.requestBookings(partner.headers, stops.map { it.pk }, startDate)

        api.assertSuccess(ourSearch)
        assertThat(api.statesOf(ourSearch)).containsExactlyInAnyOrderEntriesOf(stops.associate { it.pk to AVAILABLE })
        api.assertSuccess(otherSearch)
        assertThat(api.statesOf(otherSearch)).containsExactlyInAnyOrderEntriesOf(stops.associate { it.pk to AVAILABLE })
        api.assertSuccess(created)
        assertThat(api.outcomes(created)).containsExactlyElementsOf(stops.map { it.pk to BOOKED_OK })
        val saved = api.inTransaction { bookingsOf(agencyId) }
        assertThat(saved.map { it.stopId }).containsExactlyInAnyOrderElementsOf(stops.map { it.pk })
        assertThat(saved.map { it.bookingGroupId }.distinct()).containsExactly(api.data(created).uuid("bookingGroupId"))
        assertNoZoneBlock(ourSearch, otherSearch, created)
    }

    @Test
    fun `검색 상태는 우리 부킹과 부킹됨과 부킹 가능 가운데 먼저 맞는 것이고 구역은 보지 않는다`() {
        val agencyId = api.saveAgency()
        val otherAgencyId = api.saveAgency()
        val partner = api.readyPartner(agencyId)
        api.saveZone("PARTNER", agencyId, OUR_REGION)
        val stops = api.inTransaction {
            saveStops(
                StopSpec("$token 구역 밖 우리 부킹", region = NO_ZONE_REGION),
                StopSpec("$token 구역 밖 다른 회사 부킹", region = NO_ZONE_REGION),
                StopSpec("$token 구역 밖 계약", region = NO_ZONE_REGION),
                StopSpec("$token 계약 있는 우리 가부킹 완료", region = OUR_REGION),
                StopSpec("$token 다른 회사 부킹", region = OUR_REGION),
                StopSpec("$token 비어 있음", region = OUR_REGION),
                StopSpec("$token 계약 있는 우리 확정", region = NO_ZONE_REGION),
            )
        }
        val start = startDate.startInKorea()
        val ours = api.inTransaction {
            val outside = insertPartnerBooking(agencyId, stops[0], requesterId = partner.member.id)
            insertPartnerBooking(otherAgencyId, stops[1])
            insertContract(stops[2], start.minusDays(10), start.plusDays(30))
            val approved = insertPartnerBooking(agencyId, stops[3], ReservationStatus.APPROVED, requesterId = partner.member.id)
            insertContract(stops[3], start.plusDays(10), start.plusDays(40))
            insertPartnerBooking(otherAgencyId, stops[4])
            val confirmed = insertPartnerBooking(agencyId, stops[6], ReservationStatus.CONFIRMED, requesterId = partner.member.id)
            insertContract(stops[6], start.plusDays(10), start.plusDays(40))
            listOf(outside.id, approved.id, confirmed.id)
        }

        val response = api.searchStops(partner.headers, token, startDate)

        api.assertSuccess(response)
        assertThat(api.statesOf(response)).containsExactlyInAnyOrderEntriesOf(
            mapOf(
                stops[0].pk to OURS,
                stops[1].pk to BOOKED,
                stops[2].pk to BOOKED,
                stops[3].pk to OURS,
                stops[4].pk to BOOKED,
                stops[5].pk to AVAILABLE,
                stops[6].pk to OURS,
            ),
        )
        val ourBookings = api.items(response).filter { it.has("ourBooking") }.associate {
            it.uuid("stopId") to (it.path("ourBooking").uuid("bookingId") to it.path("ourBooking").path("status").asString())
        }
        assertThat(ourBookings).containsExactlyInAnyOrderEntriesOf(
            mapOf(stops[0].pk to (ours[0] to "PENDING"), stops[3].pk to (ours[1] to "APPROVED"), stops[6].pk to (ours[2] to "CONFIRMED")),
        )
        assertNoZoneBlock(response)
    }

    @Test
    fun `등급이 없거나 관리 대상이 아닌 정류장만 R0015이고 구역 밖 정류장은 신청되며 결과는 요청 순서다`() {
        val agencyId = api.saveAgency()
        val partner = api.readyPartner(agencyId)
        api.saveZone("PARTNER", agencyId, OUR_REGION)
        val stops = api.inTransaction {
            saveStops(
                StopSpec("$token 우리 구역", region = OUR_REGION),
                StopSpec("$token 등급 없는 구역 밖", region = NO_ZONE_REGION, grade = null),
                StopSpec("$token 구역 밖", region = NO_ZONE_REGION),
                StopSpec("$token 관리 대상 아님", grade = null, managed = false),
                StopSpec("$token 지역 확인 전"),
            )
        }

        val created = api.requestBookings(partner.headers, stops.map { it.pk }, startDate)
        val rejected = api.requestBookings(partner.headers, listOf(stops[3].pk, stops[1].pk), startDate)

        api.assertSuccess(created)
        assertThat(api.outcomes(created)).containsExactly(
            stops[0].pk to BOOKED_OK,
            stops[1].pk to NOT_BOOKABLE,
            stops[2].pk to BOOKED_OK,
            stops[3].pk to NOT_BOOKABLE,
            stops[4].pk to BOOKED_OK,
        )
        assertThat(api.data(created).has("bookingGroupId")).isTrue()
        api.assertSuccess(rejected)
        assertThat(api.outcomes(rejected)).containsExactly(stops[3].pk to NOT_BOOKABLE, stops[1].pk to NOT_BOOKABLE)
        assertThat(api.data(rejected).has("bookingGroupId")).isFalse()
        assertThat(api.inTransaction { bookingsOf(agencyId) }.map { it.stopId })
            .containsExactlyInAnyOrder(stops[0].pk, stops[2].pk, stops[4].pk)
        assertNoZoneBlock(created, rejected)
    }

    @Test
    fun `모든 정류장이 다른 회사 구역이거나 구역 없는 지역이어도 200으로 모두 신청되고 bookingGroupId가 있다`() {
        val agencyId = api.saveAgency()
        val partner = api.readyPartner(agencyId)
        api.saveZone("PARTNER", agencyId, OUR_REGION)
        api.saveZone("PARTNER", api.saveAgency(), OTHER_REGION)
        val stops = api.inTransaction {
            saveStops(StopSpec("$token 다른 회사 구역", region = OTHER_REGION), StopSpec("$token 구역 없음", region = NO_ZONE_REGION))
        }

        val response = api.requestBookings(partner.headers, stops.map { it.pk }, startDate)

        assertThat(response.statusCode()).isEqualTo(200)
        api.assertSuccess(response)
        val result = api.data(response)
        assertThat(result.names()).containsExactlyInAnyOrder("bookingGroupId", "successCount", "failureCount", "results")
        assertThat(result.path("successCount").asInt() to result.path("failureCount").asInt()).isEqualTo(2 to 0)
        assertThat(api.outcomes(response)).containsExactly(stops[0].pk to BOOKED_OK, stops[1].pk to BOOKED_OK)
        val saved = api.inTransaction { bookingsOf(agencyId) }
        assertThat(saved.map { it.stopId }).containsExactlyInAnyOrder(stops[0].pk, stops[1].pk)
        assertThat(saved.map { it.bookingGroupId }.distinct()).containsExactly(result.uuid("bookingGroupId"))
        assertNoZoneBlock(response)
    }

    @Test
    fun `요청 본문과 쿼리에 다른 회사의 agencyId를 넣어도 로그인한 파트너의 회사로 처리한다`() {
        val agencyId = api.saveAgency()
        val otherAgencyId = api.saveAgency()
        val partner = api.readyPartner(agencyId)
        val other = api.readyPartner(otherAgencyId)
        val stops = api.inTransaction { saveStops(StopSpec("$token 신청"), StopSpec("$token 다른 회사 부킹")) }
        api.inTransaction { insertPartnerBooking(otherAgencyId, stops[1], requesterId = other.member.id) }
        val otherAgencyQuery = "&agencyId=$otherAgencyId"

        val created = api.requestBookings(partner.headers, listOf(stops[0].pk), startDate, ""","agencyId":"$otherAgencyId"""")

        api.assertSuccess(created)
        assertThat(api.outcomes(created)).containsExactly(stops[0].pk to BOOKED_OK)
        val saved = api.inTransaction { bookingsOn(stops[0]) }.single()
        assertThat(saved.agencyId to saved.memberId).isEqualTo(agencyId to partner.member.id)

        val me = api.send("GET", "/partner/me?agencyId=$otherAgencyId", partner.headers)
        val ourList = api.myBookings(partner.headers, otherAgencyQuery)
        val otherList = api.myBookings(other.headers)
        val search = api.searchStops(partner.headers, token, startDate, otherAgencyQuery)
        val board = api.bookingBoard(partner.headers, token, otherAgencyQuery)

        listOf(me, ourList, otherList, search, board).forEach(api::assertSuccess)
        assertThat(api.data(me).uuid("agencyId")).isEqualTo(agencyId)
        assertThat(api.data(me).path("bookingCount").asLong()).isEqualTo(1L)
        assertThat(api.items(ourList).map { it.uuid("stopId") }).containsExactly(stops[0].pk)
        assertThat(api.items(otherList).map { it.uuid("stopId") }).containsExactly(stops[1].pk)
        assertThat(api.statesOf(search)).containsExactlyInAnyOrderEntriesOf(mapOf(stops[0].pk to OURS, stops[1].pk to BOOKED))
        assertThat(api.items(board).associate { it.uuid("stopId") to it.path("ours").asBoolean() })
            .containsExactlyInAnyOrderEntriesOf(mapOf(stops[0].pk to true, stops[1].pk to false))
    }

    @Test
    fun `검색 시작일이 어제거나 빠지면 400이고 오늘은 받는다`() {
        val partner = api.readyPartner()
        val stop = api.inTransaction { saveStops(StopSpec("$token 정류장")) }.single()

        val yesterday = api.searchStops(partner.headers, token, today.minusDays(1))
        val missing = api.send("GET", "/partner/stops?keyword=$token", partner.headers)
        val todaySearch = api.searchStops(partner.headers, token, today)

        api.assertRejected(yesterday, 400, VALIDATION_FAIL)
        api.assertRejected(missing, 400, VALIDATION_FAIL)
        api.assertSuccess(todaySearch)
        assertThat(api.statesOf(todaySearch)).containsExactlyEntriesOf(mapOf(stop.pk to AVAILABLE))
    }

    @Test
    fun `희망 시작일이 어제거나 빠지면 다른 신청 정보가 맞고 구역 밖 정류장만 있어도 400이고 부킹이 생기지 않으며 오늘은 받는다`() {
        val agencyId = api.saveAgency()
        val partner = api.readyPartner(agencyId)
        api.saveZone("PARTNER", agencyId, OUR_REGION)
        val stops = api.inTransaction { saveStops(StopSpec("$token 지역 확인 전"), StopSpec("$token 구역 밖", region = NO_ZONE_REGION)) }
        val yesterday = today.minusDays(1)

        val rejected = listOf(
            api.requestBookings(partner.headers, listOf(stops[0].pk), yesterday),
            api.requestBookings(partner.headers, listOf(stops[1].pk), yesterday),
            api.requestBookings(partner.headers, stops.map { it.pk }, yesterday),
            api.send("POST", "/partner/bookings", partner.headers, """{"stopIds":["${stops[0].pk}"]${BookingForm().fields()}}"""),
            api.send(
                "POST",
                "/partner/bookings",
                partner.headers,
                """{"stopIds":["${stops[0].pk}"],"desiredStartDate":null${BookingForm().fields()}}""",
            ),
        )

        rejected.forEach { api.assertRejected(it, 400, VALIDATION_FAIL) }
        assertThat(api.inTransaction { bookingsOf(agencyId) }).isEmpty()

        val accepted = api.requestBookings(partner.headers, listOf(stops[0].pk), today)

        api.assertSuccess(accepted)
        assertThat(api.outcomes(accepted)).containsExactly(stops[0].pk to BOOKED_OK)
        assertThat(api.inTransaction { bookingsOf(agencyId) }.single().desiredStartDate).isEqualTo(today)
    }

    @Test
    fun `stopIds가 비었거나 빠졌거나 100개를 넘으면 400이고 100개는 받는다`() {
        val partner = api.readyPartner()
        val ids = (1..101).map { UUID.randomUUID() }

        val rejected = listOf(
            api.requestBookings(partner.headers, emptyList(), startDate),
            api.requestBookings(partner.headers, ids, startDate),
            api.send("POST", "/partner/bookings", partner.headers, """{"desiredStartDate":"$startDate"${BookingForm().fields()}}"""),
        )
        val hundred = api.requestBookings(partner.headers, ids.take(100), startDate)

        rejected.forEach { api.assertRejected(it, 400, VALIDATION_FAIL) }
        api.assertSuccess(hundred)
        val outcomes = api.outcomes(hundred)
        assertThat(outcomes.map { it.first }).containsExactlyElementsOf(ids.take(100))
        assertThat(outcomes.map { it.second }).doesNotContain(BOOKED_OK)
        assertThat(api.data(hundred).path("failureCount").asInt()).isEqualTo(100)
    }

    @Test
    fun `DB 자리가 없어 저장하지 못한 정류장은 요청 전체가 아니라 정류장마다 BULKHEAD_FULL 결과로 돌아온다`() {
        val agencyId = api.saveAgency()
        val partner = api.readyPartner(agencyId)
        val stops = api.inTransaction { saveStops(StopSpec("$token 정류장 1"), StopSpec("$token 정류장 2")) }
        val database = bulkheadRegistry.bulkhead(bulkheadProperties.databaseName)
        hook.around = { create -> database.whileFull(create) }

        val full = api.requestBookings(partner.headers, stops.map { it.pk }, startDate)

        api.assertSuccess(full)
        assertThat(api.outcomes(full)).containsExactly(stops[0].pk to BULKHEAD_FULL, stops[1].pk to BULKHEAD_FULL)
        assertThat(api.inTransaction { bookingsOf(agencyId) }).isEmpty()

        hook.around = null
        val retried = api.requestBookings(partner.headers, stops.map { it.pk }, startDate)

        api.assertSuccess(retried)
        assertThat(api.outcomes(retried)).containsExactly(stops[0].pk to BOOKED_OK, stops[1].pk to BOOKED_OK)
    }

    /** 구역 밖 상태와 구역 밖 코드가 응답 어디에도 없다 */
    private fun assertNoZoneBlock(vararg responses: HttpResponse<String>) = responses.forEach { response ->
        assertThat(response.body()).describedAs(response.uri().path).doesNotContain(OUT_OF_ZONE, OUT_OF_ZONE_CODE)
    }

    private companion object {

        const val MONTHS = 3
        const val AVAILABLE = "AVAILABLE"
        const val BOOKED = "BOOKED"
        const val OURS = "OURS"
        const val OUT_OF_ZONE = "OUT_OF_ZONE"
        const val NOT_BOOKABLE = "R0015"
        const val ALREADY_BOOKED = "R0016"
        const val OUT_OF_ZONE_CODE = "A0057"
        const val VALIDATION_FAIL = "00260"
        const val BULKHEAD_FULL = "00270"
        const val OUR_REGION = "41110"
        const val OTHER_REGION = "11110"
        const val NO_ZONE_REGION = "11140"
    }
}
