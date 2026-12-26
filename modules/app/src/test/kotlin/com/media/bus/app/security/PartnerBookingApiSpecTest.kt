package com.media.bus.app.security

import com.media.bus.app.support.BOOKED_OK
import com.media.bus.app.support.BookingForm
import com.media.bus.app.support.BookingStop
import com.media.bus.app.support.ConfirmSpec
import com.media.bus.app.support.ContactSpec
import com.media.bus.app.support.LoggedIn
import com.media.bus.app.support.PartnerApiFixture
import com.media.bus.app.support.PartnerApiFixture.Companion.MEMBER_NAME
import com.media.bus.app.support.PartnerApiTestConfig
import com.media.bus.app.support.StopSpec
import com.media.bus.app.support.agencyName
import com.media.bus.app.support.bookingBoard
import com.media.bus.app.support.bookingDetail
import com.media.bus.app.support.bookingRow
import com.media.bus.app.support.bookingsOn
import com.media.bus.app.support.cancelBooking
import com.media.bus.app.support.insertMemberReservation
import com.media.bus.app.support.insertPartnerBooking
import com.media.bus.app.support.insertStopPrice
import com.media.bus.app.support.items
import com.media.bus.app.support.koreaToday
import com.media.bus.app.support.myBookings
import com.media.bus.app.support.names
import com.media.bus.app.support.newSearchToken
import com.media.bus.app.support.outcomes
import com.media.bus.app.support.partnerMe
import com.media.bus.app.support.passHold
import com.media.bus.app.support.prepareBookingTables
import com.media.bus.app.support.requestBookings
import com.media.bus.app.support.saveStops
import com.media.bus.app.support.searchStops
import com.media.bus.app.support.uuid
import com.media.bus.app.web.BusAppContextTest
import com.media.bus.contract.entity.member.MemberType
import com.media.bus.reservation.booking.service.PartnerBookingFacade
import com.media.bus.reservation.reservation.entity.enums.BookingChannel
import com.media.bus.reservation.reservation.entity.enums.ReservationStatus
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.context.ApplicationContext
import org.springframework.context.annotation.Import
import tools.jackson.databind.JsonNode
import java.math.BigDecimal
import java.net.http.HttpResponse
import java.time.OffsetDateTime
import java.util.*

/** 파트너 API의 응답 칸, 다른 회사 정보 숨김, 한도와 사용 수, 이력의 사유를 실제 요청으로 확인한다 */
@BusAppContextTest
@Import(PartnerApiTestConfig::class)
@DisplayName("파트너 API 응답")
class PartnerBookingApiSpecTest {

    @Autowired
    private lateinit var api: PartnerApiFixture

    @Autowired
    private lateinit var context: ApplicationContext

    private val token = newSearchToken()
    private val startDate = koreaToday().plusDays(30)

    @BeforeEach
    fun setUp() = api.prepareBookingTables()

    @Test
    fun `내 정보는 계약의 칸 그대로 계정과 회사와 한도를 돌려준다`() {
        val agencyId = api.saveAgency()
        val partner = api.readyPartner(agencyId)

        val response = api.partnerMe(partner.headers)

        api.assertSuccess(response)
        val me = api.data(response)
        assertThat(me.names()).containsExactlyInAnyOrder(
            "memberId",
            "loginId",
            "memberName",
            "agencyId",
            "agencyName",
            "bookingLimit",
            "bookingCount",
        )
        assertThat(me.uuid("memberId")).isEqualTo(partner.member.id)
        assertThat(me.path("loginId").asString()).isEqualTo(partner.member.loginId)
        assertThat(me.path("memberName").asString()).isEqualTo(MEMBER_NAME)
        assertThat(me.uuid("agencyId")).isEqualTo(agencyId)
        assertThat(me.path("agencyName").asString()).isEqualTo(api.agencyName(agencyId))
        assertThat(me.path("bookingLimit").asInt()).isEqualTo(BOOKING_LIMIT)
        assertThat(me.path("bookingCount").asLong()).isZero()
    }

    @Test
    fun `사용 수는 동료와 가부킹 완료와 확정된 부킹까지 세고 만료 시각이 지났거나 취소된 부킹과 다른 회사 부킹은 세지 않는다`() {
        val agencyId = api.saveAgency()
        val otherAgencyId = api.saveAgency()
        val partner = api.readyPartner(agencyId)
        val colleague = api.readyPartner(agencyId, COLLEAGUE_NAME)
        val other = api.readyPartner(otherAgencyId)
        val stops = api.inTransaction { saveStops(*(1..6).map { StopSpec("$token 정류장 $it") }.toTypedArray()) }
        val mine = bookedIds(api.requestBookings(partner.headers, listOf(stops[0].pk, stops[1].pk), startDate))
        bookedIds(api.requestBookings(colleague.headers, listOf(stops[2].pk), startDate))
        api.inTransaction {
            insertPartnerBooking(agencyId, stops[3], ReservationStatus.APPROVED)
            insertPartnerBooking(otherAgencyId, stops[4])
            insertPartnerBooking(agencyId, stops[5], ReservationStatus.CONFIRMED)
        }

        assertThat(listOf(partner, colleague, other).map(::bookingCount)).containsExactly(5L, 5L, 1L)

        api.inTransaction { passHold(mine[0]) }
        assertThat(bookingCount(partner)).isEqualTo(4L)

        api.assertSuccess(api.cancelBooking(partner.headers, mine[1]))
        assertThat(listOf(partner, colleague, other).map(::bookingCount)).containsExactly(3L, 3L, 1L)
        assertThat(api.data(api.partnerMe(partner.headers)).path("bookingLimit").asInt()).isEqualTo(BOOKING_LIMIT)
    }

    @Test
    fun `정류장 검색은 계약의 칸 그대로 부킹할 수 있는 정류장만 돌려주고 우리 부킹에만 ourBooking이 있으며 만료가 없으면 holdExpiresAt이 빠진다`() {
        val partner = api.readyPartner()
        val stops = api.inTransaction {
            saveStops(
                StopSpec("$token 가 비어 있음"),
                StopSpec("$token 나 우리 부킹"),
                StopSpec("$token 다 번호 없음", hasArsNo = false),
                StopSpec("$token 라 등급 없음", grade = null),
                StopSpec("$token 마 관리 안 함", managed = false),
            )
        }
        val bookingId = bookedIds(api.requestBookings(partner.headers, listOf(stops[1].pk), startDate)).single()

        val response = api.searchStops(partner.headers, token, startDate)

        api.assertSuccess(response)
        assertThat(api.data(response).names()).containsExactlyInAnyOrderElementsOf(PAGE_NAMES)
        assertThat(api.data(response).path("totalCnt").asLong()).isEqualTo(3L)
        val byStop = api.items(response).associateBy { it.uuid("stopId") }
        assertThat(byStop.keys).containsExactlyInAnyOrder(stops[0].pk, stops[1].pk, stops[2].pk)
        assertStop(byStop.getValue(stops[0].pk), stops[0], "AVAILABLE")
        assertStop(byStop.getValue(stops[2].pk), stops[2], "AVAILABLE")
        val ours = byStop.getValue(stops[1].pk)
        assertStop(ours, stops[1], "OURS", "ourBooking")
        val ourBooking = ours.path("ourBooking")
        assertThat(api.inTransaction { bookingRow(bookingId) }.holdExpiresAt).isNull()
        assertThat(ourBooking.names()).containsExactlyInAnyOrder("bookingId", "status")
        assertThat(ourBooking.uuid("bookingId")).isEqualTo(bookingId)
        assertThat(ourBooking.path("status").asString()).isEqualTo("PENDING")
    }

    @Test
    fun `현황판은 지금 잡힌 정류장마다 정류장 ID와 번호와 이름과 우리 것인지와 상태와 확정의 광고 종료일만 돌려준다`() {
        val agencyId = api.saveAgency()
        val otherAgencyId = api.saveAgency()
        val partner = api.readyPartner(agencyId)
        val stops = api.inTransaction {
            saveStops(
                StopSpec("$token 우리 부킹"),
                StopSpec("$token 다른 회사 부킹"),
                StopSpec("$token 회원 예약"),
                StopSpec("$token 번호 없는 확정", hasArsNo = false),
                StopSpec("$token 비어 있음"),
                StopSpec("$token 만료 시각 지남"),
                StopSpec("$token 가부킹 완료"),
            )
        }
        val adEndDate = koreaToday().plusDays(150)
        bookedIds(api.requestBookings(partner.headers, listOf(stops[0].pk), startDate))
        api.inTransaction {
            insertPartnerBooking(otherAgencyId, stops[1], advertiserName = OTHER_ADVERTISER, memo = OTHER_MEMO, contact = OTHER_CONTACT)
            insertMemberReservation(stops[2])
            insertPartnerBooking(
                otherAgencyId,
                stops[3],
                ReservationStatus.CONFIRMED,
                contact = OTHER_CONTACT,
                confirm = ConfirmSpec(contractEndDate = adEndDate),
            )
            passHold(insertPartnerBooking(otherAgencyId, stops[5]).id)
            insertPartnerBooking(otherAgencyId, stops[6], ReservationStatus.APPROVED)
        }

        val response = api.bookingBoard(partner.headers, token)

        api.assertSuccess(response)
        assertThat(api.data(response).names()).containsExactlyInAnyOrderElementsOf(PAGE_NAMES)
        val rows = api.items(response).associateBy { it.uuid("stopId") }
        assertThat(rows.mapValues { it.value.path("ours").asBoolean() }).containsExactlyInAnyOrderEntriesOf(
            mapOf(stops[0].pk to true, stops[1].pk to false, stops[2].pk to false, stops[3].pk to false, stops[6].pk to false),
        )
        assertThat(rows.mapValues { it.value.path("status").asString() }).containsExactlyInAnyOrderEntriesOf(
            mapOf(
                stops[0].pk to "PENDING",
                stops[1].pk to "PENDING",
                stops[2].pk to "PENDING",
                stops[3].pk to "CONFIRMED",
                stops[6].pk to "APPROVED",
            ),
        )
        assertThat(rows.getValue(stops[3].pk).path("adEndDate").asString()).isEqualTo(adEndDate.toString())
        (stops.take(4) + stops[6]).forEach { stop ->
            val row = rows.getValue(stop.pk)
            val endDateName = "adEndDate".takeIf { stop == stops[3] }
            assertThat(row.names()).containsExactlyInAnyOrderElementsOf(
                listOfNotNull("stopId", stop.arsNo?.let { "arsNo" }, "stopName", "ours", "status", endDateName),
            )
            assertThat(row.path("stopName").asString()).isEqualTo(stop.name)
            assertThat(row.get("arsNo")?.asString()).isEqualTo(stop.arsNo)
        }
    }

    @Test
    fun `신청 결과는 계약의 칸 그대로이고 부킹은 로그인한 파트너의 회사와 계정으로 만료 없이 저장된다`() {
        val agencyId = api.saveAgency()
        val partner = api.readyPartner(agencyId)
        val stops = api.inTransaction { saveStops(StopSpec("$token 등급 있음"), StopSpec("$token 등급 없음", grade = null)) }

        val response = api.requestBookings(partner.headers, stops.map { it.pk }, startDate, form = FORM)

        api.assertSuccess(response)
        val result = api.data(response)
        assertThat(result.names()).containsExactlyInAnyOrder("bookingGroupId", "successCount", "failureCount", "results")
        assertThat(result.path("successCount").asInt() to result.path("failureCount").asInt()).isEqualTo(1 to 1)
        assertThat(api.outcomes(response)).containsExactly(stops[0].pk to BOOKED_OK, stops[1].pk to NOT_BOOKABLE)
        val (success, failure) = result.path("results").toList()
        assertThat(success.names()).containsExactlyInAnyOrder("stopId", "success", "bookingId")
        assertThat(failure.names()).containsExactlyInAnyOrder("stopId", "success", "errorCode", "message")
        val saved = api.inTransaction { bookingRow(success.uuid("bookingId")) }
        assertThat(saved.stopId).isEqualTo(stops[0].pk)
        assertThat(saved.channel).isEqualTo(BookingChannel.PARTNER)
        assertThat(saved.agencyId).isEqualTo(agencyId)
        assertThat(saved.memberId).isEqualTo(partner.member.id)
        assertThat(saved.bookingGroupId).isEqualTo(result.uuid("bookingGroupId"))
        assertThat(saved.status).isEqualTo(ReservationStatus.PENDING)
        assertThat(saved.desiredStartDate).isEqualTo(startDate)
        assertThat(saved.advertiserName to saved.memo).isEqualTo(ADVERTISER to MEMO)
        assertThat(saved.contractMonths).isEqualTo(FORM.contractMonths)
        assertThat(listOf(saved.contactName, saved.contactPhone, saved.contactEmail))
            .containsExactly(FORM.contactName, FORM.contactPhone, FORM.contactEmail)
        assertThat(saved.holdExpiresAt).isNull()
        assertThat(saved.confirmGroupId).isNull()
        assertThat(api.inTransaction { bookingsOn(stops[1]) }).isEmpty()
    }

    @Test
    fun `내 부킹 목록과 상세는 계약의 칸 그대로이고 동료가 신청한 것도 신청한 직원 이름과 담당자와 함께 나온다`() {
        val agencyId = api.saveAgency()
        val partner = api.readyPartner(agencyId)
        val colleague = api.readyPartner(agencyId, COLLEAGUE_NAME)
        val stops = api.inTransaction {
            saveStops(StopSpec("$token 광고주 있음"), StopSpec("$token 동료 신청"), StopSpec("$token 다른 회사"))
        }
        val mine = bookedIds(api.requestBookings(partner.headers, listOf(stops[0].pk), startDate, form = FORM)).single()
        val colleagues = bookedIds(api.requestBookings(colleague.headers, listOf(stops[1].pk), startDate, form = COLLEAGUE_FORM)).single()
        val otherAgencyId = api.saveAgency()
        api.inTransaction { insertPartnerBooking(otherAgencyId, stops[2]) }

        val list = api.myBookings(partner.headers)

        api.assertSuccess(list)
        assertThat(api.data(list).names()).containsExactlyInAnyOrderElementsOf(PAGE_NAMES)
        val byId = api.items(list).associateBy { it.uuid("bookingId") }
        assertThat(byId.keys).containsExactlyInAnyOrder(mine, colleagues)
        val first = byId.getValue(mine)
        val saved = api.inTransaction { bookingRow(mine) }
        assertThat(first.names()).containsExactlyInAnyOrderElementsOf(BOOKING_NAMES + "memo")
        assertThat(first.uuid("bookingGroupId")).isEqualTo(saved.bookingGroupId)
        assertThat(first.uuid("stopId")).isEqualTo(stops[0].pk)
        assertThat(first.path("arsNo").asString()).isEqualTo(stops[0].arsNo)
        assertThat(first.path("stopName").asString()).isEqualTo(stops[0].name)
        assertThat(first.path("status").asString()).isEqualTo("PENDING")
        assertThat(first.path("desiredStartDate").asString()).isEqualTo(startDate.toString())
        assertThat(first.path("advertiserName").asString() to first.path("memo").asString()).isEqualTo(ADVERTISER to MEMO)
        assertThat(first.path("contractMonths").asInt()).isEqualTo(FORM.contractMonths)
        assertThat(contactOf(first)).containsExactly(FORM.contactName, FORM.contactPhone, FORM.contactEmail)
        assertThat(first.path("requesterName").asString()).isEqualTo(MEMBER_NAME)
        assertThat(dateTime(first, "createdAt")).isBeforeOrEqualTo(OffsetDateTime.now())
        assertThat(saved.holdExpiresAt).isNull()
        val second = byId.getValue(colleagues)
        assertThat(second.names()).containsExactlyInAnyOrderElementsOf(BOOKING_NAMES)
        assertThat(second.path("requesterName").asString()).isEqualTo(COLLEAGUE_NAME)
        assertThat(second.path("advertiserName").asString()).isEqualTo(COLLEAGUE_FORM.advertiserName)
        assertThat(second.path("contractMonths").asInt()).isEqualTo(COLLEAGUE_FORM.contractMonths)
        assertThat(contactOf(second)).containsExactly(COLLEAGUE_FORM.contactName, COLLEAGUE_FORM.contactPhone, COLLEAGUE_FORM.contactEmail)

        val detail = api.bookingDetail(partner.headers, mine)

        api.assertSuccess(detail)
        assertThat(api.data(detail).names()).containsExactlyInAnyOrder("booking", "history")
        assertThat(api.data(detail).path("booking")).isEqualTo(first)
        val history = api.data(detail).path("history").toList()
        assertThat(history.map { it.path("action").asString() to it.path("actorType").asString() }).containsExactly("REQUESTED" to "PARTNER")
        assertThat(history.single().names()).contains("action", "actorType", "createdAt").isSubsetOf(HISTORY_NAMES)
    }

    @Test
    fun `상세의 이력과 부킹에는 승인과 반려 사유가 있고 처리한 관리자가 누구인지는 없으며 가부킹 완료에는 확정 정보가 없다`() {
        val partner = api.readyPartner()
        val adminId = api.saveMember(MemberType.ADMIN_MASTER).id
        val stops = api.inTransaction { saveStops(StopSpec("$token 승인"), StopSpec("$token 반려")) }
        val (approved, rejected) = bookedIds(api.requestBookings(partner.headers, stops.map { it.pk }, startDate))
        val bookings = context.getBean(PartnerBookingFacade::class.java)
        bookings.approve(adminId, approved, APPROVE_REASON)
        bookings.reject(adminId, rejected, REJECT_REASON)

        val details = listOf(api.bookingDetail(partner.headers, approved), api.bookingDetail(partner.headers, rejected))

        details.forEach { detail ->
            api.assertSuccess(detail)
            assertThat(detail.body()).doesNotContain(adminId.toString())
            api.data(detail).path("history").forEach { assertThat(it.names()).isSubsetOf(HISTORY_NAMES) }
        }
        assertDecision(details[0], "APPROVED", APPROVE_REASON)
        assertDecision(details[1], "REJECTED", REJECT_REASON)
        assertThat(details.map { api.data(it).path("booking").has("confirmation") }).containsExactly(false, false)
        assertThat(details.map { api.data(it).path("booking").has("approval") }).containsExactly(false, false)
        assertThat(details.map { api.data(it).path("booking").has("holdExpiresAt") }).containsExactly(false, false)
    }

    @Test
    fun `어떤 파트너 응답에도 단가와 등급과 다른 회사의 이름과 부킹 정보와 담당자가 없고 확정 상태는 현황판에만 나온다`() {
        val agencyId = api.saveAgency()
        val otherAgencyId = api.saveAgency()
        val partner = api.readyPartner(agencyId)
        val stops = api.inTransaction {
            saveStops(
                StopSpec("$token 다른 회사 확정", grade = "SSA"),
                StopSpec("$token 우리 부킹", grade = "SSA"),
                StopSpec("$token 비어 있음", grade = "SSA"),
            )
        }
        val otherDate = koreaToday().plusDays(77)
        val other = api.inTransaction {
            stops.forEach { insertStopPrice(it, UNIT_PRICE) }
            insertPartnerBooking(
                otherAgencyId,
                stops[0],
                ReservationStatus.CONFIRMED,
                desiredStartDate = otherDate,
                advertiserName = OTHER_ADVERTISER,
                memo = OTHER_MEMO,
                contact = OTHER_CONTACT,
                confirm = ConfirmSpec(grade = "SSA", unitPrice = CONFIRMED_PRICE),
            )
        }
        val mine = bookedIds(api.requestBookings(partner.headers, listOf(stops[1].pk), startDate)).single()

        val responses = listOf(
            api.partnerMe(partner.headers),
            api.searchStops(partner.headers, token, startDate),
            api.bookingBoard(partner.headers, token),
            api.requestBookings(partner.headers, listOf(stops[0].pk, stops[2].pk), startDate),
            api.myBookings(partner.headers),
            api.bookingDetail(partner.headers, mine),
        )

        responses.forEach(api::assertSuccess)
        val otherConfirmation = checkNotNull(other.confirmation)
        val hidden = listOf(
            api.agencyName(otherAgencyId),
            other.id.toString(),
            other.bookingGroupId.toString(),
            otherConfirmation.groupId.toString(),
            otherConfirmation.contractTargetId.toString(),
            otherConfirmation.contractTargetName,
            otherDate.toString(),
            OTHER_ADVERTISER,
            OTHER_MEMO,
            OTHER_CONTACT.contactName,
            OTHER_CONTACT.contactPhone,
            OTHER_CONTACT.contactEmail,
            UNIT_PRICE.toPlainString(),
            CONFIRMED_PRICE.toPlainString(),
            "\"SSA\"",
            "APPROVED",
        )
        val board = responses[2]
        assertThat(api.items(board).associate { it.uuid("stopId") to it.path("status").asString() })
            .containsExactlyInAnyOrderEntriesOf(mapOf(stops[0].pk to "CONFIRMED", stops[1].pk to "PENDING"))
        (responses - board).forEach { assertThat(it.body()).describedAs(it.uri().path).doesNotContain("CONFIRMED") }
        responses.forEach { response ->
            assertThat(response.body()).describedAs(response.uri().path).doesNotContain(*hidden.toTypedArray())
            assertThat(namesIn(api.json(response.body()))).describedAs(response.uri().path).doesNotContainAnyElementsOf(PRICE_AND_GRADE_NAMES)
        }
    }

    private fun bookingCount(partner: LoggedIn): Long {
        val response = api.partnerMe(partner.headers)
        api.assertSuccess(response)

        return api.data(response).path("bookingCount").asLong()
    }

    /** 모든 정류장이 신청돼야 하는 요청의 부킹 ID들 */
    private fun bookedIds(response: HttpResponse<String>): List<UUID> {
        api.assertSuccess(response)
        val results = api.data(response).path("results").toList()
        assertThat(results.map { it.path("success").asBoolean() }).describedAs(response.body()).containsOnly(true)

        return results.map { it.uuid("bookingId") }
    }

    private fun assertStop(
        item: JsonNode,
        stop: BookingStop,
        state: String,
        vararg moreNames: String,
    ) {
        val expectedNames = listOfNotNull("stopId", "standardStopId", stop.arsNo?.let { "arsNo" }, "stopName", "state") + moreNames
        assertThat(item.names()).containsExactlyInAnyOrderElementsOf(expectedNames)
        assertThat(item.path("standardStopId").asString()).isEqualTo(stop.standardStopId)
        assertThat(item.get("arsNo")?.asString()).isEqualTo(stop.arsNo)
        assertThat(item.path("stopName").asString()).isEqualTo(stop.name)
        assertThat(item.path("state").asString()).isEqualTo(state)
    }

    private fun assertDecision(
        detail: HttpResponse<String>,
        status: String,
        reason: String,
    ) {
        val data = api.data(detail)
        assertThat(data.path("booking").path("status").asString()).isEqualTo(status)
        assertThat(data.path("booking").path("decisionReason").asString()).isEqualTo(reason)
        val history = data.path("history").toList().associateBy { it.path("action").asString() }
        assertThat(history.keys).containsExactlyInAnyOrder("REQUESTED", status)
        assertThat(history.getValue(status).path("reason").asString()).isEqualTo(reason)
        assertThat(history.getValue(status).path("actorType").asString()).isEqualTo("ADMIN")
        assertThat(history.getValue("REQUESTED").has("reason")).isFalse()
    }

    private fun contactOf(booking: JsonNode): List<String> =
        listOf("contactName", "contactPhone", "contactEmail").map { booking.path(it).asString() }

    private fun dateTime(node: JsonNode, name: String): OffsetDateTime = OffsetDateTime.parse(node.path(name).asString())

    /** JSON 안의 모든 칸 이름 */
    private fun namesIn(node: JsonNode): Set<String> =
        node.propertyNames().toSet() + node.toList().flatMap { namesIn(it) }

    private companion object {

        const val BOOKING_LIMIT = 200
        const val COLLEAGUE_NAME = "테스트동료"
        const val NOT_BOOKABLE = "R0015"
        const val ADVERTISER = "테스트광고주"
        const val MEMO = "테스트메모"
        const val OTHER_ADVERTISER = "다른회사광고주"
        const val OTHER_MEMO = "다른회사메모"
        const val APPROVE_REASON = "테스트 승인 사유"
        const val REJECT_REASON = "테스트 반려 사유"
        val UNIT_PRICE = BigDecimal("7654321")
        val CONFIRMED_PRICE = BigDecimal("8765432")
        val FORM = BookingForm(
            contractMonths = 6,
            advertiserName = ADVERTISER,
            contactName = "테스트담당",
            contactPhone = "010-1111-2222",
            contactEmail = "mine@example.com",
            memo = MEMO,
        )
        val COLLEAGUE_FORM = BookingForm(
            contractMonths = 12,
            advertiserName = "동료병원",
            contactName = "동료담당",
            contactPhone = "02-333-4444",
            contactEmail = "colleague@example.com",
        )
        val OTHER_CONTACT = ContactSpec("다른회사담당", "031-555-6666", "other-contact@example.com")
        val PAGE_NAMES = listOf("items", "totalCnt", "pageRows", "pageNum")
        val BOOKING_NAMES = listOf(
            "bookingId",
            "bookingGroupId",
            "stopId",
            "arsNo",
            "stopName",
            "status",
            "desiredStartDate",
            "contractMonths",
            "advertiserName",
            "contactName",
            "contactPhone",
            "contactEmail",
            "requesterName",
            "createdAt",
        )
        val HISTORY_NAMES = listOf("action", "reason", "holdExpiresAt", "actorType", "createdAt")
        val PRICE_AND_GRADE_NAMES = listOf("grade", "salesGrade", "unitPrice", "unitPriceSource", "price", "paymentType")
    }
}
