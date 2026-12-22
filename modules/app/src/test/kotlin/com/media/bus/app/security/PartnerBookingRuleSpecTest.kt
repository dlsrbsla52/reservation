package com.media.bus.app.security

import com.media.bus.app.support.BOOKED_OK
import com.media.bus.app.support.PartnerApiFixture
import com.media.bus.app.support.PartnerApiTestConfig
import com.media.bus.app.support.PartnerPortCreateHook
import com.media.bus.app.support.StopSpec
import com.media.bus.app.support.bookingBoard
import com.media.bus.app.support.bookingDetail
import com.media.bus.app.support.bookingRow
import com.media.bus.app.support.bookingsOf
import com.media.bus.app.support.bookingsOn
import com.media.bus.app.support.cancelBooking
import com.media.bus.app.support.checkStop
import com.media.bus.app.support.insertContract
import com.media.bus.app.support.insertMemberReservation
import com.media.bus.app.support.insertPartnerBooking
import com.media.bus.app.support.items
import com.media.bus.app.support.koreaToday
import com.media.bus.app.support.myBookings
import com.media.bus.app.support.names
import com.media.bus.app.support.newSearchToken
import com.media.bus.app.support.outcomes
import com.media.bus.app.support.partnerMe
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
import com.media.bus.contract.entity.member.MemberType
import com.media.bus.contract.entity.member.Permission
import com.media.bus.contract.security.LoginSite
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
import java.util.*

/** 구역 배정과 상관없는 신청, 검색어, 부킹됨 항목의 칸, 신청 결과의 묶음 번호, 읽기 권한만 있는 파트너를 실제 요청으로 확인한다 */
@BusAppContextTest
@Import(PartnerApiTestConfig::class, PartnerPortCreateHook::class)
@DisplayName("파트너 정류장 검색과 신청의 규칙")
class PartnerBookingRuleSpecTest {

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
    fun `구역 배정이 내일 시작하는 지역과 오늘 끝나는 지역의 정류장도 검색에서 AVAILABLE이고 신청된다`() {
        val agencyId = api.saveAgency()
        val partner = api.readyPartner(agencyId)
        val zoneId = createZone(agencyId)
        addDistrict(zoneId, TOMORROW_REGION, today.plusDays(1))
        val endingToday = addDistrict(zoneId, ENDING_REGION, today)
        api.assertSuccess(api.send("DELETE", "/admin/sales/zone/$zoneId/districts/$endingToday?effectiveTo=$today", api.admin().headers))
        val stops = api.inTransaction {
            saveStops(StopSpec("$token 내일부터 구역", region = TOMORROW_REGION), StopSpec("$token 오늘까지 구역", region = ENDING_REGION))
        }

        val search = api.searchStops(partner.headers, token, startDate)
        val created = api.requestBookings(partner.headers, stops.map { it.pk }, startDate)

        api.assertSuccess(search)
        assertThat(api.statesOf(search)).containsExactlyInAnyOrderEntriesOf(mapOf(stops[0].pk to AVAILABLE, stops[1].pk to AVAILABLE))
        api.assertSuccess(created)
        assertThat(api.outcomes(created)).containsExactly(stops[0].pk to BOOKED_OK, stops[1].pk to BOOKED_OK)
        assertThat(api.inTransaction { bookingsOf(agencyId) }.map { it.stopId }).containsExactlyInAnyOrder(stops[0].pk, stops[1].pk)
        assertNoZoneBlock(search, created)
    }

    @Test
    fun `시도 단위로 배정한 구역 밖의 다른 시도 정류장도 검색에서 AVAILABLE이고 신청된다`() {
        val agencyId = api.saveAgency()
        val partner = api.readyPartner(agencyId)
        api.saveZone("PARTNER", agencyId, SIDO_REGION)
        val stops = api.inTransaction {
            saveStops(StopSpec("$token 시도 안", region = SIGUNGU_IN_SIDO), StopSpec("$token 다른 시도", region = SIGUNGU_OUTSIDE))
        }

        val search = api.searchStops(partner.headers, token, startDate)
        val created = api.requestBookings(partner.headers, stops.map { it.pk }, startDate)

        api.assertSuccess(search)
        assertThat(api.statesOf(search)).containsExactlyInAnyOrderEntriesOf(mapOf(stops[0].pk to AVAILABLE, stops[1].pk to AVAILABLE))
        api.assertSuccess(created)
        assertThat(api.outcomes(created)).containsExactly(stops[0].pk to BOOKED_OK, stops[1].pk to BOOKED_OK)
        assertThat(api.inTransaction { bookingsOf(agencyId) }.map { it.stopId }).containsExactlyInAnyOrder(stops[0].pk, stops[1].pk)
        assertNoZoneBlock(search, created)
    }

    @Test
    fun `부킹됨 정류장 항목에는 정류장 칸과 상태만 있다`() {
        val otherAgencyId = api.saveAgency()
        val partner = api.readyPartner()
        val stops = api.inTransaction {
            saveStops(
                StopSpec("$token 다른 회사 신청"),
                StopSpec("$token 다른 회사 완료"),
                StopSpec("$token 회원 예약"),
                StopSpec("$token 계약", hasArsNo = false),
                StopSpec("$token 다른 회사 확정"),
            )
        }
        val start = startDate.startInKorea()
        api.inTransaction {
            insertPartnerBooking(otherAgencyId, stops[0], advertiserName = "다른회사광고주", memo = "다른회사메모")
            insertPartnerBooking(otherAgencyId, stops[1], ReservationStatus.APPROVED, holdExpiresAt = null)
            insertMemberReservation(stops[2])
            insertContract(stops[3], start.minusDays(10), start.plusDays(30), ContractStatus.ACTIVE)
            insertPartnerBooking(otherAgencyId, stops[4], ReservationStatus.CONFIRMED, advertiserName = "다른회사병원")
        }

        val search = api.searchStops(partner.headers, token, startDate)

        api.assertSuccess(search)
        val byStop = api.items(search).associateBy { it.uuid("stopId") }
        assertThat(byStop.keys).containsExactlyInAnyOrderElementsOf(stops.map { it.pk })
        stops.forEach { stop ->
            val item = byStop.getValue(stop.pk)
            assertThat(item.names()).containsExactlyInAnyOrderElementsOf(
                listOfNotNull("stopId", "standardStopId", stop.arsNo?.let { "arsNo" }, "stopName", "state"),
            )
            assertThat(item.path("state").asString()).isEqualTo(BOOKED)
        }
    }

    @Test
    fun `정류장 검색과 현황판은 검색어에 맞는 정류장만 돌려준다`() {
        val partner = api.readyPartner()
        val otherToken = newSearchToken()
        val stops = api.inTransaction { saveStops(StopSpec("$token 맞음"), StopSpec("$otherToken 안 맞음")) }
        val created = api.requestBookings(partner.headers, stops.map { it.pk }, startDate)
        api.assertSuccess(created)
        assertThat(api.outcomes(created).map { it.second }).containsOnly(BOOKED_OK)

        val search = api.searchStops(partner.headers, token, startDate)
        val otherSearch = api.searchStops(partner.headers, otherToken, startDate)
        val board = api.bookingBoard(partner.headers, token)

        listOf(search, otherSearch, board).forEach(api::assertSuccess)
        assertThat(api.items(search).map { it.uuid("stopId") }).containsExactly(stops[0].pk)
        assertThat(api.data(search).path("totalCnt").asLong()).isEqualTo(1L)
        assertThat(api.items(otherSearch).map { it.uuid("stopId") }).containsExactly(stops[1].pk)
        assertThat(api.items(board).map { it.uuid("stopId") }).containsExactly(stops[0].pk)
    }

    @Test
    fun `저장을 시도한 정류장이 모두 실패해도 bookingGroupId가 있다`() {
        val agencyId = api.saveAgency()
        val otherAgencyId = api.saveAgency()
        val partner = api.readyPartner(agencyId)
        val stops = api.inTransaction { saveStops(StopSpec("$token 다른 회사 부킹"), StopSpec("$token 계약")) }
        val start = startDate.startInKorea()
        api.inTransaction {
            insertPartnerBooking(otherAgencyId, stops[0], holdExpiresAt = null)
            insertContract(stops[1], start.minusDays(10), start.plusDays(30))
        }

        val response = api.requestBookings(partner.headers, stops.map { it.pk }, startDate)

        api.assertSuccess(response)
        val result = api.data(response)
        assertThat(result.names()).containsExactlyInAnyOrder("bookingGroupId", "successCount", "failureCount", "results")
        assertThat(result.path("successCount").asInt() to result.path("failureCount").asInt()).isEqualTo(0 to 2)
        assertThat(api.outcomes(response)).containsExactly(stops[0].pk to ALREADY_BOOKED, stops[1].pk to ALREADY_BOOKED)
        assertThat(api.inTransaction { bookingsOf(agencyId) }).isEmpty()
    }

    @Test
    fun `DB 자리가 없으면 구역 밖 정류장도 다른 정류장처럼 정류장마다 BULKHEAD_FULL이고 결과는 요청 순서다`() {
        val agencyId = api.saveAgency()
        val partner = api.readyPartner(agencyId)
        api.saveZone("PARTNER", agencyId, SIGUNGU_IN_SIDO)
        val stops = api.inTransaction {
            saveStops(
                StopSpec("$token 구역 안", region = SIGUNGU_IN_SIDO),
                StopSpec("$token 구역 밖", region = SIGUNGU_OUTSIDE),
                StopSpec("$token 지역 확인 전"),
            )
        }
        val database = bulkheadRegistry.bulkhead(bulkheadProperties.databaseName)
        hook.around = { create -> database.whileFull(create) }

        val full = api.requestBookings(partner.headers, stops.map { it.pk }, startDate)

        api.assertSuccess(full)
        assertThat(api.outcomes(full)).containsExactly(
            stops[0].pk to BULKHEAD_FULL,
            stops[1].pk to BULKHEAD_FULL,
            stops[2].pk to BULKHEAD_FULL,
        )
        assertThat(api.data(full).path("successCount").asInt() to api.data(full).path("failureCount").asInt()).isEqualTo(0 to 3)
        assertThat(api.inTransaction { bookingsOf(agencyId) }).isEmpty()
        assertNoZoneBlock(full)
    }

    @Test
    fun `읽기 권한만 있는 파트너는 조회는 되고 신청과 취소는 403이며 아무것도 바뀌지 않는다`() {
        val agencyId = api.saveAgency()
        val partner = api.readyPartner(agencyId)
        val stops = api.inTransaction { saveStops(StopSpec("$token 부킹됨"), StopSpec("$token 비어 있음")) }
        val bookingId = api.inTransaction { insertPartnerBooking(agencyId, stops[0], requesterId = partner.member.id).id }
        val readOnly = api.loggedIn(partner.member, MemberType.PARTNER, LoginSite.ADMIN, setOf(Permission.READ))

        val reads = listOf(
            api.partnerMe(readOnly.headers),
            api.searchStops(readOnly.headers, token, startDate),
            api.bookingBoard(readOnly.headers, token),
            api.myBookings(readOnly.headers),
            api.bookingDetail(readOnly.headers, bookingId),
            api.checkStop(readOnly.headers, stops[1].standardStopId, startDate),
        )
        val writes = listOf(
            api.requestBookings(readOnly.headers, listOf(stops[1].pk), startDate),
            api.cancelBooking(readOnly.headers, bookingId),
        )

        reads.forEach(api::assertSuccess)
        assertThat(api.items(reads[3]).map { it.uuid("bookingId") }).containsExactly(bookingId)
        assertThat(api.data(reads[5]).toList().map { it.uuid("stopId") }).containsExactly(stops[1].pk)
        writes.forEach { api.assertRejected(it, 403, AUTHORIZATION_FAIL) }
        assertThat(api.inTransaction { bookingRow(bookingId).status }).isEqualTo(ReservationStatus.PENDING)
        assertThat(api.inTransaction { bookingsOn(stops[1]) }).isEmpty()
    }

    /** 구역 밖 상태와 구역 밖 코드가 응답 어디에도 없다 */
    private fun assertNoZoneBlock(vararg responses: HttpResponse<String>) = responses.forEach { response ->
        assertThat(response.body()).describedAs(response.uri().path).doesNotContain(OUT_OF_ZONE, OUT_OF_ZONE_CODE)
    }

    /** 회사의 파트너 구역을 만들고 ID를 돌려준다 */
    private fun createZone(agencyId: UUID): String {
        val name = "구역-${UUID.randomUUID().toString().take(8)}"
        val created = api.send(
            "POST",
            "/admin/sales/zone",
            api.admin().headers,
            """{"name":"$name","zoneType":"PARTNER","agencyId":"$agencyId"}""",
        )
        api.assertSuccess(created)

        return api.data(created).path("id").asString()
    }

    /** 구역에 지역 하나를 [effectiveFrom]부터 넣고 배정 ID를 돌려준다 */
    private fun addDistrict(
        zoneId: String,
        regionCode: String,
        effectiveFrom: LocalDate,
    ): String {
        val body = """{"regionCodes":["$regionCode"],"effectiveFrom":"$effectiveFrom"}"""
        val added = api.send("POST", "/admin/sales/zone/$zoneId/districts", api.admin().headers, body)
        api.assertSuccess(added)

        return api.data(added).path("districts").single { it.path("regionCode").asString() == regionCode }.path("id").asString()
    }

    private companion object {

        const val AVAILABLE = "AVAILABLE"
        const val BOOKED = "BOOKED"
        const val OUT_OF_ZONE = "OUT_OF_ZONE"
        const val OUT_OF_ZONE_CODE = "A0057"
        const val ALREADY_BOOKED = "R0016"
        const val BULKHEAD_FULL = "00270"
        const val AUTHORIZATION_FAIL = "00230"
        const val SIDO_REGION = "41"
        const val SIGUNGU_IN_SIDO = "41110"
        const val SIGUNGU_OUTSIDE = "11110"
        const val TOMORROW_REGION = "41110"
        const val ENDING_REGION = "11110"
    }
}
