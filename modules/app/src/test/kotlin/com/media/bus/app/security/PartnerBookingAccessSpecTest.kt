package com.media.bus.app.security

import com.media.bus.app.support.BookingStop
import com.media.bus.app.support.PartnerApiFixture
import com.media.bus.app.support.PartnerApiTestConfig
import com.media.bus.app.support.StopSpec
import com.media.bus.app.support.bookingBoard
import com.media.bus.app.support.bookingDetail
import com.media.bus.app.support.bookingRow
import com.media.bus.app.support.bookingsOn
import com.media.bus.app.support.cancelBooking
import com.media.bus.app.support.historyActors
import com.media.bus.app.support.insertMemberReservation
import com.media.bus.app.support.insertPartnerBooking
import com.media.bus.app.support.items
import com.media.bus.app.support.koreaToday
import com.media.bus.app.support.myBookings
import com.media.bus.app.support.newSearchToken
import com.media.bus.app.support.partnerMe
import com.media.bus.app.support.prepareBookingTables
import com.media.bus.app.support.readyPartnerNamed
import com.media.bus.app.support.requestBookings
import com.media.bus.app.support.saveStops
import com.media.bus.app.support.searchStops
import com.media.bus.app.support.statesOf
import com.media.bus.app.support.uuid
import com.media.bus.app.web.BusAppContextTest
import com.media.bus.contract.entity.member.MemberType
import com.media.bus.contract.entity.member.Permission
import com.media.bus.contract.security.LoginSite
import com.media.bus.iam.sales.entity.SalesAgencyEntity
import com.media.bus.iam.sales.entity.enums.SalesAgencyStatus
import com.media.bus.reservation.booking.entity.enums.BookingAction
import com.media.bus.reservation.reservation.entity.enums.ReservationStatus
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.EnumSource
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.context.annotation.Import
import java.net.http.HttpResponse
import java.util.*

/** 파트너 부킹을 다른 회사에서 보거나 취소할 수 없는지와 파트너 API를 부를 수 있는 계정을 실제 요청으로 확인한다 */
@BusAppContextTest
@Import(PartnerApiTestConfig::class)
@DisplayName("파트너 부킹의 회사 경계와 접근")
class PartnerBookingAccessSpecTest {

    @Autowired
    private lateinit var api: PartnerApiFixture

    private val token = newSearchToken()
    private val startDate = koreaToday().plusDays(30)

    @BeforeEach
    fun setUp() = api.prepareBookingTables()

    @Test
    fun `다른 회사 부킹과 회원 예약과 없는 부킹의 상세와 취소는 404 R0017이고 부킹은 그대로다`() {
        val partner = api.readyPartner()
        val otherAgencyId = api.saveAgency()
        val stops = api.inTransaction { saveStops(StopSpec("$token 다른 회사"), StopSpec("$token 회원")) }
        val (otherBooking, memberReservation) = api.inTransaction {
            listOf(insertPartnerBooking(otherAgencyId, stops[0]).id, insertMemberReservation(stops[1]))
        }

        listOf(otherBooking, memberReservation, UUID.randomUUID()).forEach { bookingId ->
            api.assertRejected(api.bookingDetail(partner.headers, bookingId), 404, BOOKING_NOT_FOUND)
            api.assertRejected(api.cancelBooking(partner.headers, bookingId), 404, BOOKING_NOT_FOUND)
        }
        assertThat(api.inTransaction { listOf(otherBooking, memberReservation).map { bookingRow(it).status } })
            .containsOnly(ReservationStatus.PENDING)
        val list = api.myBookings(partner.headers)
        api.assertSuccess(list)
        assertThat(api.items(list)).isEmpty()
    }

    @Test
    fun `동료가 신청한 부킹을 보고 취소할 수 있고 이력에 취소한 계정이 남는다`() {
        val agencyId = api.saveAgency()
        val partner = api.readyPartner(agencyId)
        val colleague = api.readyPartnerNamed(agencyId, COLLEAGUE_NAME)
        val stop = api.inTransaction { saveStops(StopSpec("$token 동료 신청")) }.single()
        val created = api.requestBookings(colleague.headers, listOf(stop.pk), startDate)
        api.assertSuccess(created)
        val bookingId = api.data(created).path("results")[0].uuid("bookingId")

        val detail = api.bookingDetail(partner.headers, bookingId)
        val cancelled = api.cancelBooking(partner.headers, bookingId)

        api.assertSuccess(detail)
        assertThat(api.data(detail).path("booking").path("requesterName").asString()).isEqualTo(COLLEAGUE_NAME)
        api.assertSuccess(cancelled)
        assertThat(api.json(cancelled.body()).has("data")).describedAs(cancelled.body()).isFalse()
        assertThat(api.inTransaction { bookingRow(bookingId).status }).isEqualTo(ReservationStatus.CANCELLED)
        assertThat(api.inTransaction { historyActors(bookingId) }).contains(BookingAction.CANCELLED to partner.member.id)
        val after = api.bookingDetail(colleague.headers, bookingId)
        api.assertSuccess(after)
        assertThat(api.data(after).path("booking").path("status").asString()).isEqualTo("CANCELLED")
        assertThat(api.data(after).path("booking").has("holdExpiresAt")).isFalse()
        val actions = api.data(after).path("history").toList().map { it.path("action").asString() }
        assertThat(actions).containsExactlyInAnyOrder("REQUESTED", "CANCELLED")
        val search = api.searchStops(partner.headers, token, startDate)
        api.assertSuccess(search)
        assertThat(api.statesOf(search)).containsExactlyEntriesOf(mapOf(stop.pk to "AVAILABLE"))
    }

    @ParameterizedTest
    @EnumSource(MemberType::class, names = ["ADMIN_USER", "ADMIN_MASTER", "ADMIN_DEVELOPER"])
    fun `관리자는 모든 권한이 있어도 모든 파트너 API가 403이다`(type: MemberType) {
        val target = prepareTarget(api.saveAgency(), UUID.randomUUID())
        val admin = api.admin(type)

        everyPartnerApi(admin.headers, target).forEach { api.assertRejected(it, 403, AUTHORIZATION_FAIL) }
        assertUntouched(target)
    }

    @ParameterizedTest
    @EnumSource(MemberType::class, names = ["MEMBER", "BUSINESS"])
    fun `일반 회원은 모든 파트너 API가 403이다`(type: MemberType) {
        val target = prepareTarget(api.saveAgency(), UUID.randomUUID())
        val member = api.loggedIn(api.saveMember(type), type, LoginSite.USER)

        api.assertLoggedIn(member.headers)
        everyPartnerApi(member.headers, target).forEach { api.assertRejected(it, 403, AUTHORIZATION_FAIL) }
        assertUntouched(target)
    }

    @Test
    fun `거래 중지 API를 부르면 세션이 끝나 모든 파트너 API가 401 A0031이다`() {
        val agencyId = api.saveAgency()
        val partner = api.readyPartner(agencyId)
        val target = prepareTarget(agencyId, partner.member.id)
        api.assertSuccess(api.partnerMe(partner.headers))

        api.changeAgency(agencyId, SalesAgencyStatus.INACTIVE)

        everyPartnerApi(partner.headers, target).forEach { api.assertRejected(it, 401, LOGIN_REQUIRED) }
        assertUntouched(target)
    }

    @Test
    fun `세션이 남은 채 DB에서만 거래가 중지됐거나 회사에 연결되지 않은 파트너는 모든 파트너 API가 403 A0049다`() {
        val agencyId = api.saveAgency()
        val partner = api.readyPartner(agencyId)
        val target = prepareTarget(agencyId, partner.member.id)
        api.assertSuccess(api.partnerMe(partner.headers))
        val unlinked = api.loggedIn(
            api.saveMember(MemberType.PARTNER),
            MemberType.PARTNER,
            LoginSite.ADMIN,
            setOf(Permission.READ, Permission.WRITE),
        )

        api.inTransaction { SalesAgencyEntity[agencyId].status = SalesAgencyStatus.INACTIVE }

        listOf(partner, unlinked).forEach { login ->
            everyPartnerApi(login.headers, target).forEach { api.assertRejected(it, 403, PARTNER_NOT_ALLOWED) }
        }
        assertUntouched(target)
    }

    /** 부킹이 하나 있는 정류장과 빈 정류장 */
    private fun prepareTarget(agencyId: UUID, requesterId: UUID): Target {
        val stops = api.inTransaction { saveStops(StopSpec("$token 부킹됨"), StopSpec("$token 비어 있음")) }
        val bookingId = api.inTransaction { insertPartnerBooking(agencyId, stops[0], requesterId = requesterId).id }

        return Target(bookingId, stops[1])
    }

    /** 파트너 API 일곱 개를 모두 부른다 */
    private fun everyPartnerApi(headers: Map<String, String>, target: Target): List<HttpResponse<String>> = listOf(
        api.partnerMe(headers),
        api.searchStops(headers, token, startDate),
        api.bookingBoard(headers, token),
        api.requestBookings(headers, listOf(target.freeStop.pk), startDate),
        api.myBookings(headers),
        api.bookingDetail(headers, target.bookingId),
        api.cancelBooking(headers, target.bookingId),
    )

    private fun assertUntouched(target: Target) {
        assertThat(api.inTransaction { bookingRow(target.bookingId).status }).isEqualTo(ReservationStatus.PENDING)
        assertThat(api.inTransaction { bookingsOn(target.freeStop) }).isEmpty()
    }

    /** 부를 대상: 부킹 하나와 비어 있는 정류장 */
    private data class Target(
        val bookingId: UUID,
        val freeStop: BookingStop,
    )

    private companion object {

        const val COLLEAGUE_NAME = "테스트동료"
        const val BOOKING_NOT_FOUND = "R0017"
        const val AUTHORIZATION_FAIL = "00230"
        const val LOGIN_REQUIRED = "A0031"
        const val PARTNER_NOT_ALLOWED = "A0049"
    }
}
