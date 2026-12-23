package com.media.bus.app.security

import com.media.bus.app.support.BOOKED_OK
import com.media.bus.app.support.PartnerApiFixture
import com.media.bus.app.support.PartnerApiTestConfig
import com.media.bus.app.support.StopSpec
import com.media.bus.app.support.bookingBoard
import com.media.bus.app.support.bookingRow
import com.media.bus.app.support.bookingsOf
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
import com.media.bus.app.support.searchStops
import com.media.bus.app.support.statesOf
import com.media.bus.app.support.uuid
import com.media.bus.app.support.withDefaultHoldDays
import com.media.bus.app.web.BusAppContextTest
import com.media.bus.reservation.reservation.entity.enums.ReservationStatus
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.within
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.context.annotation.Import
import tools.jackson.databind.JsonNode
import java.net.http.HttpResponse
import java.time.OffsetDateTime
import java.time.temporal.ChronoUnit
import java.util.*

/** 만료 일시가 없는 부킹(기본 유지 기간 없음)과 기본 유지 기간이 있을 때의 만료 일시를 파트너 API로 확인한다 */
@BusAppContextTest
@Import(PartnerApiTestConfig::class)
@DisplayName("파트너 API의 만료 없는 부킹")
class PartnerBookingNoExpirySpecTest {

    @Autowired
    private lateinit var api: PartnerApiFixture

    private val token = newSearchToken()
    private val startDate = koreaToday().plusDays(30)

    @BeforeEach
    fun setUp() = api.prepareBookingTables()

    @Test
    fun `만료 없는 우리 부킹은 검색에서 OURS이고 남의 만료 없는 부킹은 BOOKED이며 신청하면 그 정류장만 R0016이다`() {
        val agencyId = api.saveAgency()
        val otherAgencyId = api.saveAgency()
        val partner = api.readyPartner(agencyId)
        val stops = api.inTransaction {
            saveStops(
                StopSpec("$token 우리 신청"),
                StopSpec("$token 우리 완료"),
                StopSpec("$token 다른 회사 신청"),
                StopSpec("$token 다른 회사 완료"),
                StopSpec("$token 비어 있음"),
            )
        }
        val requested = bookedId(api.requestBookings(partner.headers, listOf(stops[0].pk), startDate))
        val approved = api.inTransaction {
            insertPartnerBooking(otherAgencyId, stops[2], holdExpiresAt = null)
            insertPartnerBooking(otherAgencyId, stops[3], ReservationStatus.APPROVED, holdExpiresAt = null)
            insertPartnerBooking(agencyId, stops[1], ReservationStatus.APPROVED, requesterId = partner.member.id, holdExpiresAt = null).id
        }
        assertThat(api.inTransaction { bookingRow(requested) }.holdExpiresAt).isNull()

        val search = api.searchStops(partner.headers, token, startDate)

        api.assertSuccess(search)
        assertThat(api.statesOf(search)).containsExactlyInAnyOrderEntriesOf(
            mapOf(stops[0].pk to OURS, stops[1].pk to OURS, stops[2].pk to BOOKED, stops[3].pk to BOOKED, stops[4].pk to AVAILABLE),
        )
        val ourBookings = api.items(search).filter { it.has("ourBooking") }.associate { it.uuid("stopId") to it.path("ourBooking") }
        assertThat(ourBookings.keys).containsExactlyInAnyOrder(stops[0].pk, stops[1].pk)
        ourBookings.values.forEach { assertThat(it.names()).containsExactlyInAnyOrder("bookingId", "status") }
        assertThat(
            ourBookings.mapValues {
                it.value.uuid("bookingId") to it.value.path("status").asString()
            },
        ).containsExactlyInAnyOrderEntriesOf(
            mapOf(stops[0].pk to (requested to "PENDING"), stops[1].pk to (approved to "APPROVED")),
        )

        val created = api.requestBookings(partner.headers, stops.drop(2).map { it.pk }, startDate)

        api.assertSuccess(created)
        assertThat(api.outcomes(created)).containsExactly(stops[2].pk to ALREADY_BOOKED, stops[3].pk to ALREADY_BOOKED, stops[4].pk to BOOKED_OK)
        assertThat(api.inTransaction { bookingsOf(agencyId) }.map { it.stopId }).containsExactlyInAnyOrder(stops[0].pk, stops[1].pk, stops[4].pk)
    }

    @Test
    fun `만료 없는 부킹은 현황판에 나오고 사용 수에 들어간다`() {
        val agencyId = api.saveAgency()
        val otherAgencyId = api.saveAgency()
        val partner = api.readyPartner(agencyId)
        val stops = api.inTransaction {
            saveStops(StopSpec("$token 우리 신청"), StopSpec("$token 우리 완료"), StopSpec("$token 다른 회사 신청"), StopSpec("$token 다른 회사 완료"))
        }
        bookedId(api.requestBookings(partner.headers, listOf(stops[0].pk), startDate))
        api.inTransaction {
            insertPartnerBooking(agencyId, stops[1], ReservationStatus.APPROVED, holdExpiresAt = null)
            insertPartnerBooking(otherAgencyId, stops[2], holdExpiresAt = null)
            insertPartnerBooking(otherAgencyId, stops[3], ReservationStatus.APPROVED, holdExpiresAt = null)
        }

        val board = api.bookingBoard(partner.headers, token)
        val me = api.partnerMe(partner.headers)

        api.assertSuccess(board)
        assertThat(api.items(board).associate { it.uuid("stopId") to it.path("ours").asBoolean() }).containsExactlyInAnyOrderEntriesOf(
            mapOf(stops[0].pk to true, stops[1].pk to true, stops[2].pk to false, stops[3].pk to false),
        )
        api.assertSuccess(me)
        assertThat(api.data(me).path("bookingCount").asLong()).isEqualTo(2L)
    }

    @Test
    fun `기본 유지 기간이 있으면 신청 결과와 검색과 목록의 holdExpiresAt이 저장된 만료 일시와 같다`() {
        val partner = api.readyPartner()
        val stop = api.inTransaction { saveStops(StopSpec("$token 유지 기간")) }.single()

        val created = api.withDefaultHoldDays(HOLD_DAYS) { api.requestBookings(partner.headers, listOf(stop.pk), startDate) }

        api.assertSuccess(created)
        val result = api.data(created).path("results").single()
        assertThat(result.names()).containsExactlyInAnyOrder("stopId", "success", "bookingId", "holdExpiresAt")
        val saved = api.inTransaction { bookingRow(result.uuid("bookingId")) }
        val savedHold = checkNotNull(saved.holdExpiresAt)
        assertThat(dateTime(result)).isCloseTo(savedHold, within(1, ChronoUnit.SECONDS))

        val search = api.searchStops(partner.headers, token, startDate)
        val list = api.myBookings(partner.headers)

        api.assertSuccess(search)
        val ourBooking = api.items(search).single().path("ourBooking")
        assertThat(ourBooking.names()).containsExactlyInAnyOrder("bookingId", "status", "holdExpiresAt")
        assertThat(dateTime(ourBooking)).isCloseTo(savedHold, within(1, ChronoUnit.SECONDS))
        api.assertSuccess(list)
        assertThat(dateTime(api.items(list).single())).isCloseTo(savedHold, within(1, ChronoUnit.SECONDS))
    }

    /** 정류장 하나를 신청한 요청의 부킹 ID */
    private fun bookedId(response: HttpResponse<String>): UUID {
        api.assertSuccess(response)
        val result = api.data(response).path("results").single()
        assertThat(result.path("success").asBoolean()).describedAs(response.body()).isTrue()

        return result.uuid("bookingId")
    }

    private fun dateTime(node: JsonNode): OffsetDateTime = OffsetDateTime.parse(node.path("holdExpiresAt").asString())

    private companion object {

        const val AVAILABLE = "AVAILABLE"
        const val BOOKED = "BOOKED"
        const val OURS = "OURS"
        const val ALREADY_BOOKED = "R0016"
        const val HOLD_DAYS = 3
    }
}
