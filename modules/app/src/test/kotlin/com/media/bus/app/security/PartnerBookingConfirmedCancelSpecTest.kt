package com.media.bus.app.security

import com.media.bus.app.support.PartnerApiFixture
import com.media.bus.app.support.PartnerApiTestConfig
import com.media.bus.app.support.StopSpec
import com.media.bus.app.support.bookingRow
import com.media.bus.app.support.cancelBooking
import com.media.bus.app.support.historyActors
import com.media.bus.app.support.insertPartnerBooking
import com.media.bus.app.support.koreaToday
import com.media.bus.app.support.newSearchToken
import com.media.bus.app.support.prepareBookingTables
import com.media.bus.app.support.saveStops
import com.media.bus.app.support.searchStops
import com.media.bus.app.support.statesOf
import com.media.bus.app.web.BusAppContextTest
import com.media.bus.reservation.booking.entity.enums.BookingAction
import com.media.bus.reservation.reservation.entity.enums.ReservationStatus
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.context.annotation.Import

/** 파트너는 가부킹 신청만 취소할 수 있고 가부킹 완료와 확정은 취소할 수 없는지 실제 요청으로 확인한다 */
@BusAppContextTest
@Import(PartnerApiTestConfig::class)
@DisplayName("파트너의 확정 부킹 취소")
class PartnerBookingConfirmedCancelSpecTest {

    @Autowired
    private lateinit var api: PartnerApiFixture

    private val token = newSearchToken()
    private val startDate = koreaToday().plusDays(30)

    @BeforeEach
    fun setUp() = api.prepareBookingTables()

    @Test
    fun `가부킹 완료와 확정된 부킹은 파트너가 취소하면 400 R0004이고 상태와 확정 그룹이 그대로이며 정류장을 계속 잡는다`() {
        val agencyId = api.saveAgency()
        val partner = api.readyPartner(agencyId)
        val stops = api.inTransaction { saveStops(StopSpec("$token 가부킹 완료"), StopSpec("$token 확정")) }
        val (approved, confirmed) = api.inTransaction {
            listOf(
                insertPartnerBooking(agencyId, stops[0], ReservationStatus.APPROVED, requesterId = partner.member.id, holdExpiresAt = null),
                insertPartnerBooking(agencyId, stops[1], ReservationStatus.CONFIRMED, requesterId = partner.member.id),
            )
        }

        val responses = listOf(approved, confirmed).map { api.cancelBooking(partner.headers, it.id) }

        responses.forEach { api.assertRejected(it, 400, NOT_CANCELLABLE) }
        val rows = api.inTransaction { listOf(approved, confirmed).map { bookingRow(it.id) } }
        assertThat(rows.map { it.status }).containsExactly(ReservationStatus.APPROVED, ReservationStatus.CONFIRMED)
        assertThat(rows[1].confirmGroupId).isEqualTo(confirmed.confirmation?.groupId)
        assertThat(api.inTransaction { listOf(approved, confirmed).flatMap { historyActors(it.id) } }.map { it.first })
            .doesNotContain(BookingAction.CANCELLED)
        val search = api.searchStops(partner.headers, token, startDate)
        api.assertSuccess(search)
        assertThat(api.statesOf(search)).containsExactlyInAnyOrderEntriesOf(mapOf(stops[0].pk to "OURS", stops[1].pk to "OURS"))
    }

    private companion object {

        const val NOT_CANCELLABLE = "R0004"
    }
}
