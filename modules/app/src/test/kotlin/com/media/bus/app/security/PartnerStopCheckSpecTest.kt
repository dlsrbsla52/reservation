package com.media.bus.app.security

import com.media.bus.app.support.BookingStop
import com.media.bus.app.support.PartnerApiFixture
import com.media.bus.app.support.PartnerApiTestConfig
import com.media.bus.app.support.StopSpec
import com.media.bus.app.support.checkStop
import com.media.bus.app.support.insertContract
import com.media.bus.app.support.insertMemberReservation
import com.media.bus.app.support.insertPartnerBooking
import com.media.bus.app.support.items
import com.media.bus.app.support.koreaToday
import com.media.bus.app.support.names
import com.media.bus.app.support.newSearchToken
import com.media.bus.app.support.prepareBookingTables
import com.media.bus.app.support.saveStops
import com.media.bus.app.support.saveZone
import com.media.bus.app.support.searchStops
import com.media.bus.app.support.startInKorea
import com.media.bus.app.support.uuid
import com.media.bus.app.web.BusAppContextTest
import com.media.bus.contract.entity.member.MemberType
import com.media.bus.contract.security.LoginSite
import com.media.bus.reservation.contract.entity.enums.ContractStatus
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
import kotlin.random.Random

/** 정류장 ID나 번호를 정확히 맞춰 부킹할 수 있는지 보는 정류장 확인 API를 실제 요청으로 확인한다 */
@BusAppContextTest
@Import(PartnerApiTestConfig::class)
@DisplayName("파트너 정류장 확인")
class PartnerStopCheckSpecTest {

    @Autowired
    private lateinit var api: PartnerApiFixture

    private val token = newSearchToken()
    private val today = koreaToday()
    private val startDate = today.plusDays(30)

    @BeforeEach
    fun setUp() = api.prepareBookingTables()

    @Test
    fun `9자리 정류장 ID와 같은 정류장 하나가 정류장 찾기와 같은 칸으로 나온다`() {
        val partner = api.readyPartner()
        val stops = api.inTransaction { saveStops(StopSpec("$token 번호 있음"), StopSpec("$token 번호 없음", hasArsNo = false)) }

        val found = stops.map { api.checkStop(partner.headers, it.standardStopId, startDate) }

        found.forEach { api.assertSuccess(it) }
        found.zip(stops).forEach { (response, stop) ->
            val item = api.data(response).toList().single()
            assertThat(item.names()).containsExactlyInAnyOrderElementsOf(
                listOfNotNull("stopId", "standardStopId", stop.arsNo?.let { "arsNo" }, "stopName", "state"),
            )
            assertThat(item.uuid("stopId")).isEqualTo(stop.pk)
            assertThat(item.path("standardStopId").asString()).isEqualTo(stop.standardStopId)
            assertThat(item.get("arsNo")?.asString()).isEqualTo(stop.arsNo)
            assertThat(item.path("stopName").asString()).isEqualTo(stop.name)
            assertThat(item.path("state").asString()).isEqualTo(AVAILABLE)
        }
    }

    @Test
    fun `번호 하나에 정류장이 둘이면 둘 다 나오고 4자리 번호는 앞에 0을 채워 찾으며 번호가 정확히 같지 않은 정류장은 나오지 않는다`() {
        val partner = api.readyPartner()
        val digits = "%04d".format(Random.nextInt(10_000))
        val shared = "0$digits"
        val similar = "1$digits"
        val stops = api.inTransaction {
            saveStops(
                StopSpec("$token 같은 번호 1", arsNo = shared),
                StopSpec("$token 같은 번호 2", arsNo = shared),
                StopSpec("$token 앞자리만 다름", arsNo = similar),
            )
        }

        val fiveDigits = api.checkStop(partner.headers, shared, startDate)
        val fourDigits = api.checkStop(partner.headers, digits, startDate)
        val similarFive = api.checkStop(partner.headers, similar, startDate)

        listOf(fiveDigits, fourDigits, similarFive).forEach { api.assertSuccess(it) }
        assertThat(stopIdsOf(fiveDigits)).containsExactlyInAnyOrder(stops[0].pk, stops[1].pk)
        assertThat(stopIdsOf(fourDigits)).containsExactlyInAnyOrder(stops[0].pk, stops[1].pk)
        assertThat(stopIdsOf(similarFive)).containsExactly(stops[2].pk)
        assertThat(api.data(fourDigits).toList().map { it.path("arsNo").asString() }).containsOnly(shared)
    }

    @Test
    fun `없는 번호와 등급이 없거나 관리 대상이 아닌 정류장은 200에 빈 목록이다`() {
        val partner = api.readyPartner()
        val stops = api.inTransaction {
            saveStops(
                StopSpec("$token 등급 있음"),
                StopSpec("$token 등급 없음", grade = null),
                StopSpec("$token 관리 대상 아님", grade = null, managed = false),
            )
        }
        val codes = listOf(
            stops[1].standardStopId,
            checkNotNull(stops[1].arsNo),
            stops[2].standardStopId,
            checkNotNull(stops[2].arsNo),
            "999999999",
        )

        val responses = codes.map { api.checkStop(partner.headers, it, startDate) }

        responses.forEach { response ->
            api.assertSuccess(response)
            assertThat(api.data(response).isArray).describedAs(response.body()).isTrue()
            assertThat(api.data(response).toList()).describedAs(response.body()).isEmpty()
        }
        assertThat(stopIdsOf(api.checkStop(partner.headers, stops[0].standardStopId, startDate))).containsExactly(stops[0].pk)
    }

    @Test
    fun `정류장 확인의 상태와 우리 부킹은 개월 수를 주든 안 주든 같은 조건의 정류장 찾기와 같고 구역은 보지 않는다`() {
        val agencyId = api.saveAgency()
        val otherAgencyId = api.saveAgency()
        val partner = api.readyPartner(agencyId)
        api.saveZone("PARTNER", otherAgencyId, OTHER_REGION)
        val stops = api.inTransaction {
            saveStops(
                StopSpec("$token 우리 신청"),
                StopSpec("$token 우리 확정"),
                StopSpec("$token 다른 회사 가부킹 완료"),
                StopSpec("$token 회원 예약"),
                StopSpec("$token 기간 안 계약"),
                StopSpec("$token 기간 뒤 계약"),
                StopSpec("$token 다른 회사 구역", region = OTHER_REGION),
            )
        }
        val start = startDate.startInKorea()
        val periodEnd = startDate.plusMonths(MONTHS.toLong()).startInKorea()
        api.inTransaction {
            insertPartnerBooking(agencyId, stops[0], requesterId = partner.member.id)
            insertPartnerBooking(agencyId, stops[1], ReservationStatus.CONFIRMED, requesterId = partner.member.id)
            insertPartnerBooking(otherAgencyId, stops[2], ReservationStatus.APPROVED, holdExpiresAt = null)
            insertMemberReservation(stops[3])
            insertContract(stops[4], start.plusDays(10), start.plusDays(40))
            insertContract(stops[5], periodEnd.plusDays(10), periodEnd.plusDays(100), ContractStatus.PENDING)
        }

        val withoutMonths = compare(partner.headers, stops, "")
        val withMonths = compare(partner.headers, stops, "&contractMonths=$MONTHS")

        assertThat(withoutMonths).containsExactly(OURS, OURS, BOOKED, BOOKED, BOOKED, BOOKED, AVAILABLE)
        assertThat(withMonths).containsExactly(OURS, OURS, BOOKED, BOOKED, BOOKED, AVAILABLE, AVAILABLE)
    }

    @Test
    fun `code가 9자리나 4·5자리 숫자가 아니거나 빠지고 시작일이 어제이거나 빠지면 400이고 오늘은 받는다`() {
        val partner = api.readyPartner()
        val stop = api.inTransaction { saveStops(StopSpec("$token 형식")) }.single()
        val codes = listOf("", "123", "123456", "1234567", "12345678", "1234567890", "12a45", "-1234")

        val rejected = codes.map { api.checkStop(partner.headers, it, startDate) } +
            api.send("GET", "/partner/stops/check?startDate=$startDate", partner.headers) +
            api.checkStop(partner.headers, stop.standardStopId, today.minusDays(1)) +
            api.send("GET", "/partner/stops/check?code=${stop.standardStopId}", partner.headers)
        val accepted = api.checkStop(partner.headers, stop.standardStopId, today)

        rejected.forEach { api.assertRejected(it, 400, VALIDATION_FAIL) }
        api.assertSuccess(accepted)
        assertThat(stopIdsOf(accepted)).containsExactly(stop.pk)
    }

    @Test
    fun `관리자와 일반 회원은 정류장 확인이 403이다`() {
        val stop = api.inTransaction { saveStops(StopSpec("$token 권한")) }.single()
        val admin = api.admin()
        val member = api.loggedIn(api.saveMember(MemberType.MEMBER), MemberType.MEMBER, LoginSite.USER)

        listOf(admin, member).forEach { api.assertRejected(api.checkStop(it.headers, stop.standardStopId, startDate), 403, AUTHORIZATION_FAIL) }
    }

    /** 정류장마다 정류장 확인과 정류장 찾기의 항목이 같은지 보고 상태를 정류장 순서로 돌려준다 */
    private fun compare(
        headers: Map<String, String>,
        stops: List<BookingStop>,
        extra: String,
    ): List<String> {
        val search = api.searchStops(headers, token, startDate, extra)
        api.assertSuccess(search)
        assertThat(search.body()).doesNotContain(OUT_OF_ZONE)
        val searched = api.items(search).associateBy { it.uuid("stopId") }

        return stops.map { stop ->
            val checked = api.checkStop(headers, stop.standardStopId, startDate, extra)
            api.assertSuccess(checked)
            val item: JsonNode = api.data(checked).toList().single()
            assertThat(item).describedAs(stop.name).isEqualTo(searched.getValue(stop.pk))
            item.path("state").asString()
        }
    }

    private fun stopIdsOf(response: HttpResponse<String>): List<UUID> = api.data(response).toList().map { it.uuid("stopId") }

    private companion object {

        const val MONTHS = 3
        const val AVAILABLE = "AVAILABLE"
        const val BOOKED = "BOOKED"
        const val OURS = "OURS"
        const val OUT_OF_ZONE = "OUT_OF_ZONE"
        const val VALIDATION_FAIL = "00260"
        const val AUTHORIZATION_FAIL = "00230"
        const val OTHER_REGION = "11110"
    }
}
