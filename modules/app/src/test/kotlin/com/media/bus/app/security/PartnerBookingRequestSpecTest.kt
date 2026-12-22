package com.media.bus.app.security

import com.media.bus.app.support.BOOKED_OK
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
import java.util.*

/** 파트너의 정류장 검색 상태, 부킹 신청의 정류장별 결과, 입력 검증을 실제 요청으로 확인한다 */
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
                StopSpec("$token 다른 회사 확정"),
                StopSpec("$token 회원 예약"),
                StopSpec("$token 비어 있음"),
            )
        }
        val taken = api.inTransaction {
            listOf(
                insertPartnerBooking(otherAgencyId, stops[0]).id,
                insertPartnerBooking(otherAgencyId, stops[1], ReservationStatus.APPROVED).id,
                insertMemberReservation(stops[2]),
            )
        }

        val search = api.searchStops(partner.headers, token, startDate)
        val created = api.requestBookings(partner.headers, stops.map { it.pk }, startDate)

        api.assertSuccess(search)
        assertThat(api.statesOf(search)).containsExactlyInAnyOrderEntriesOf(
            mapOf(stops[0].pk to BOOKED, stops[1].pk to BOOKED, stops[2].pk to BOOKED, stops[3].pk to AVAILABLE),
        )
        assertThat(api.items(search).filter { it.has("ourBooking") }).isEmpty()
        api.assertSuccess(created)
        assertThat(api.outcomes(created)).containsExactly(
            stops[0].pk to ALREADY_BOOKED,
            stops[1].pk to ALREADY_BOOKED,
            stops[2].pk to ALREADY_BOOKED,
            stops[3].pk to BOOKED_OK,
        )
        assertThat(api.inTransaction { taken.map { bookingRow(it).status } })
            .containsExactly(ReservationStatus.PENDING, ReservationStatus.APPROVED, ReservationStatus.PENDING)
        assertThat(api.inTransaction { bookingsOf(agencyId) }.map { it.stopId }).containsExactly(stops[3].pk)
    }

    @Test
    fun `희망 시작일 뒤에 끝나는 계약이 있으면 아직 시작하지 않았어도 검색에서 BOOKED이고 신청하면 R0016이다`() {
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
    fun `구역 밖 정류장은 OUT_OF_ZONE이고 신청하면 그 정류장만 A0057이며 지역이 없는 정류장은 신청된다`() {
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
        assertThat(api.statesOf(ourSearch)).containsExactlyInAnyOrderEntriesOf(
            mapOf(stops[0].pk to AVAILABLE, stops[1].pk to OUT_OF_ZONE, stops[2].pk to OUT_OF_ZONE, stops[3].pk to AVAILABLE),
        )
        api.assertSuccess(otherSearch)
        assertThat(api.statesOf(otherSearch)).containsExactlyInAnyOrderEntriesOf(
            mapOf(stops[0].pk to OUT_OF_ZONE, stops[1].pk to AVAILABLE, stops[2].pk to OUT_OF_ZONE, stops[3].pk to AVAILABLE),
        )
        api.assertSuccess(created)
        assertThat(api.outcomes(created)).containsExactly(
            stops[0].pk to BOOKED_OK,
            stops[1].pk to OUT_OF_ZONE_CODE,
            stops[2].pk to OUT_OF_ZONE_CODE,
            stops[3].pk to BOOKED_OK,
        )
        val saved = api.inTransaction { bookingsOf(agencyId) }
        assertThat(saved.map { it.stopId }).containsExactlyInAnyOrder(stops[0].pk, stops[3].pk)
        assertThat(saved.map { it.bookingGroupId }.distinct()).containsExactly(api.data(created).uuid("bookingGroupId"))
        assertThat(api.inTransaction { bookingsOn(stops[1]) + bookingsOn(stops[2]) }).isEmpty()
    }

    @Test
    fun `검색 상태는 우리 부킹과 구역 밖과 부킹됨과 부킹 가능 가운데 먼저 맞는 것이다`() {
        val agencyId = api.saveAgency()
        val otherAgencyId = api.saveAgency()
        val partner = api.readyPartner(agencyId)
        api.saveZone("PARTNER", agencyId, OUR_REGION)
        val stops = api.inTransaction {
            saveStops(
                StopSpec("$token 구역 밖 우리 부킹", region = NO_ZONE_REGION),
                StopSpec("$token 구역 밖 다른 회사 부킹", region = NO_ZONE_REGION),
                StopSpec("$token 구역 밖 계약", region = NO_ZONE_REGION),
                StopSpec("$token 계약 있는 우리 확정", region = OUR_REGION),
                StopSpec("$token 다른 회사 부킹", region = OUR_REGION),
                StopSpec("$token 비어 있음", region = OUR_REGION),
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
            listOf(outside.id, approved.id)
        }

        val response = api.searchStops(partner.headers, token, startDate)

        api.assertSuccess(response)
        assertThat(api.statesOf(response)).containsExactlyInAnyOrderEntriesOf(
            mapOf(
                stops[0].pk to OURS,
                stops[1].pk to OUT_OF_ZONE,
                stops[2].pk to OUT_OF_ZONE,
                stops[3].pk to OURS,
                stops[4].pk to BOOKED,
                stops[5].pk to AVAILABLE,
            ),
        )
        val ourBookings = api.items(response).filter { it.has("ourBooking") }.associate {
            it.uuid("stopId") to (it.path("ourBooking").uuid("bookingId") to it.path("ourBooking").path("status").asString())
        }
        assertThat(ourBookings).containsExactlyInAnyOrderEntriesOf(
            mapOf(stops[0].pk to (ours[0] to "PENDING"), stops[3].pk to (ours[1] to "APPROVED")),
        )
    }

    @Test
    fun `등급이 없는 정류장은 구역 밖이어도 R0015이고 결과는 요청 순서다`() {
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
        val rejected = api.requestBookings(partner.headers, listOf(stops[3].pk, stops[2].pk, stops[1].pk), startDate)

        api.assertSuccess(created)
        assertThat(api.outcomes(created)).containsExactly(
            stops[0].pk to BOOKED_OK,
            stops[1].pk to NOT_BOOKABLE,
            stops[2].pk to OUT_OF_ZONE_CODE,
            stops[3].pk to NOT_BOOKABLE,
            stops[4].pk to BOOKED_OK,
        )
        assertThat(api.data(created).has("bookingGroupId")).isTrue()
        api.assertSuccess(rejected)
        assertThat(api.outcomes(rejected)).containsExactly(
            stops[3].pk to NOT_BOOKABLE,
            stops[2].pk to OUT_OF_ZONE_CODE,
            stops[1].pk to NOT_BOOKABLE,
        )
        assertThat(api.data(rejected).has("bookingGroupId")).isFalse()
        assertThat(api.inTransaction { bookingsOf(agencyId) }.map { it.stopId }).containsExactlyInAnyOrder(stops[0].pk, stops[4].pk)
    }

    @Test
    fun `모든 정류장이 구역 밖이면 200으로 정류장마다 A0057만 오고 bookingGroupId가 없다`() {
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
        assertThat(result.names()).containsExactlyInAnyOrder("successCount", "failureCount", "results")
        assertThat(result.path("successCount").asInt() to result.path("failureCount").asInt()).isEqualTo(0 to 2)
        assertThat(api.outcomes(response)).containsExactly(stops[0].pk to OUT_OF_ZONE_CODE, stops[1].pk to OUT_OF_ZONE_CODE)
        assertThat(api.inTransaction { bookingsOf(agencyId) }).isEmpty()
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
    fun `희망 시작일이 어제거나 빠지면 구역 밖 정류장만 있어도 400이고 부킹이 생기지 않으며 오늘은 받는다`() {
        val agencyId = api.saveAgency()
        val partner = api.readyPartner(agencyId)
        api.saveZone("PARTNER", agencyId, OUR_REGION)
        val stops = api.inTransaction { saveStops(StopSpec("$token 지역 확인 전"), StopSpec("$token 구역 밖", region = NO_ZONE_REGION)) }
        val yesterday = today.minusDays(1)

        val rejected = listOf(
            api.requestBookings(partner.headers, listOf(stops[0].pk), yesterday),
            api.requestBookings(partner.headers, listOf(stops[1].pk), yesterday),
            api.requestBookings(partner.headers, stops.map { it.pk }, yesterday),
            api.send("POST", "/partner/bookings", partner.headers, """{"stopIds":["${stops[0].pk}"]}"""),
            api.send("POST", "/partner/bookings", partner.headers, """{"stopIds":["${stops[0].pk}"],"desiredStartDate":null}"""),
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
            api.send("POST", "/partner/bookings", partner.headers, """{"desiredStartDate":"$startDate"}"""),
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

    private companion object {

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
