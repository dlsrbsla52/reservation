package com.media.bus.app.security

import com.media.bus.app.support.PartnerApiFixture
import com.media.bus.app.support.PartnerApiTestConfig
import com.media.bus.app.support.PartnerBookingAdminFixture
import com.media.bus.app.support.bookingDetail
import com.media.bus.app.support.cancelBooking
import com.media.bus.app.support.items
import com.media.bus.app.support.myBookings
import com.media.bus.app.web.BusAppContextTest
import com.media.bus.reservation.reservation.entity.enums.ReservationStatus
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.context.ApplicationContext
import org.springframework.context.annotation.Import
import java.util.*

/** 기본 유지 기간으로 만료 일시가 생긴 부킹이 끝나면 관리자와 파트너의 목록·상세 응답에 만료 일시가 없는지 실제 요청과 DB(H2)로 확인한다 */
@BusAppContextTest
@Import(PartnerApiTestConfig::class)
@DisplayName("끝난 부킹의 만료 일시")
class PartnerBookingEndedHoldSpecTest {

    @Autowired
    private lateinit var api: PartnerApiFixture

    @Autowired
    private lateinit var context: ApplicationContext

    private val fx by lazy { PartnerBookingAdminFixture(api, context) }
    private val master by lazy { api.admin() }

    @BeforeEach
    fun setUp() = fx.prepare()

    @Test
    fun `반려와 가부킹 취소와 파트너 취소와 만료로 끝난 부킹은 관리자와 파트너의 목록과 상세에 만료 일시가 없고 신청과 가부킹 완료는 있다`() {
        fx.holdDays(7)
        val agency = fx.agency()
        val partner = api.readyPartner(agency.id)
        val ids = fx.book(agency.id, partner.member.id, *Array(7) { fx.stop() })
        val (pending, approved, rejected, cancelled, partnerCancelled) = ids
        val (expiredPending, expiredApproved) = ids.drop(5)
        fx.approveDirectly(approved, cancelled, expiredApproved)
        val ended = listOf(rejected, cancelled, partnerCancelled, expiredPending, expiredApproved)
        val before = shownHolds(agency.id, partner.headers, ids)

        val codes = listOf(
            fx.reject(master.headers, listOf(rejected), "반려 사유"),
            fx.cancelApproval(master.headers, listOf(cancelled), "가부킹 취소 사유"),
        ).flatMap(fx::codes)
        api.assertSuccess(api.cancelBooking(partner.headers, partnerCancelled))
        fx.expire(expiredPending)
        fx.expire(expiredApproved)
        val after = shownHolds(agency.id, partner.headers, ids)

        assertThat(codes).containsExactly(rejected.toString() to null, cancelled.toString() to null)
        assertThat(ended.map(fx::statusOf)).containsExactly(
            ReservationStatus.REJECTED,
            ReservationStatus.REJECTED,
            ReservationStatus.CANCELLED,
            ReservationStatus.EXPIRED,
            ReservationStatus.EXPIRED,
        )
        assertThat(ids.flatMap { before.getValue(it) }).describedAs("끝내기 전").doesNotContainNull().hasSize(ids.size * VIEWS)
        assertThat(ended.flatMap { after.getValue(it) }).describedAs("끝낸 뒤").containsOnlyNulls().hasSize(ended.size * VIEWS)
        assertThat(listOf(pending, approved).flatMap { after.getValue(it) }).describedAs("신청과 가부킹 완료").doesNotContainNull()
            .hasSize(2 * VIEWS)
    }

    /** 부킹마다 관리자 목록, 관리자 상세, 파트너 목록, 파트너 상세가 보여 주는 holdExpiresAt. 없거나 null이면 null이다 */
    private fun shownHolds(
        agencyId: UUID,
        partnerHeaders: Map<String, String>,
        ids: List<UUID>,
    ): Map<UUID, List<String?>> {
        val adminList = fx.items(fx.list(master.headers, "?agencyId=$agencyId")).associateBy { it.path("bookingId").asString() }
        val partnerResponse = api.myBookings(partnerHeaders)
        api.assertSuccess(partnerResponse)
        val partnerList = api.items(partnerResponse).associateBy { it.path("bookingId").asString() }
        assertThat(adminList.keys).describedAs("관리자 목록").containsAll(ids.map(UUID::toString))
        assertThat(partnerList.keys).describedAs("파트너 목록").containsAll(ids.map(UUID::toString))

        return ids.associateWith { id ->
            val adminDetail = fx.detail(master.headers, id)
            val partnerDetail = api.bookingDetail(partnerHeaders, id)
            api.assertSuccess(adminDetail)
            api.assertSuccess(partnerDetail)
            listOf(
                fx.textOrNull(adminList.getValue(id.toString()), HOLD),
                fx.textOrNull(api.data(adminDetail).path("booking"), HOLD),
                fx.textOrNull(partnerList.getValue(id.toString()), HOLD),
                fx.textOrNull(api.data(partnerDetail).path("booking"), HOLD),
            )
        }
    }

    private companion object {

        const val HOLD = "holdExpiresAt"

        const val VIEWS = 4
    }
}
