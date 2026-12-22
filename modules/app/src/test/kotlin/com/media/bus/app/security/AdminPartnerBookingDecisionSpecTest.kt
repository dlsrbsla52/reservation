package com.media.bus.app.security

import com.media.bus.app.support.KST
import com.media.bus.app.support.PartnerApiFixture
import com.media.bus.app.support.PartnerApiTestConfig
import com.media.bus.app.support.PartnerBookingAdminFixture
import com.media.bus.app.support.PartnerBookingAdminFixture.Companion.EMPTY_REGION
import com.media.bus.app.support.PartnerBookingAdminFixture.Companion.HOME_REGION
import com.media.bus.app.support.PartnerBookingAdminFixture.Companion.RIVAL_REGION
import com.media.bus.app.web.BusAppContextTest
import com.media.bus.iam.audit.AuditAction
import com.media.bus.iam.audit.entity.enumerated.AuditActorType
import com.media.bus.iam.audit.entity.enumerated.AuditResult
import com.media.bus.iam.sales.entity.enums.SalesAgencyStatus
import com.media.bus.reservation.reservation.entity.enums.ReservationStatus
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.context.ApplicationContext
import org.springframework.context.annotation.Import
import java.net.http.HttpResponse
import java.time.OffsetDateTime
import java.time.temporal.ChronoUnit
import java.util.*

/** 부킹 관리의 건별 승인·반려·가부킹 취소·기한 변경, 승인 규칙(거래 중지·등급), 감사 로그를 실제 요청과 DB(H2)로 확인한다 */
@BusAppContextTest
@Import(PartnerApiTestConfig::class)
@DisplayName("부킹 관리 처리")
class AdminPartnerBookingDecisionSpecTest {

    @Autowired
    private lateinit var api: PartnerApiFixture

    @Autowired
    private lateinit var context: ApplicationContext

    private val fx by lazy { PartnerBookingAdminFixture(api, context) }
    private val master by lazy { api.admin() }

    @BeforeEach
    fun setUp() = fx.prepare()

    @Test
    fun `승인은 건마다 따로 처리하고 결과를 요청 순서로 돌려주며 확정 그룹을 만들지 않는다`() {
        val agency = fx.agency()
        val (first, approved, last) = fx.book(agency.id, fx.partner(agency.id).id, fx.stop(), fx.stop(), fx.stop())
        fx.approveDirectly(approved)
        val unknown = UUID.randomUUID()
        val approvedBefore = fx.snapshot(approved)

        val response = fx.approve(master.headers, listOf(first, approved, unknown, last), "확인함")

        assertThat(fx.outcomes(response).map { Triple(it.bookingId, it.errorCode, it.hasMessage) }).containsExactly(
            Triple(first.toString(), null, false),
            Triple(approved.toString(), "R0006", true),
            Triple(unknown.toString(), "R0017", true),
            Triple(last.toString(), null, false),
        )
        assertThat(counts(response)).isEqualTo(2 to 2)
        assertThat(listOf(first, last).map { fx.snapshot(it).let { snapshot -> snapshot.status to snapshot.confirmGroupId } })
            .containsOnly(ReservationStatus.APPROVED to null)
        assertThat(fx.snapshot(approved)).isEqualTo(approvedBefore)
        assertThat(fx.groupCount(agency.id)).isZero()
    }

    @Test
    fun `반려와 가부킹 취소와 기한 변경은 건마다 따로 처리하고 결과를 요청 순서로 돌려준다`() {
        val agency = fx.agency()
        val (pending, first, second, later) = fx.book(agency.id, fx.partner(agency.id).id, fx.stop(), fx.stop(), fx.stop(), fx.stop())
        fx.approveDirectly(first, second, later)
        val until = OffsetDateTime.now(KST).plusDays(20).truncatedTo(ChronoUnit.SECONDS)
        fx.setHoldExpiresAt(later, until.plusDays(10))
        val unknown = UUID.randomUUID()

        val rejected = fx.reject(master.headers, listOf(first, pending), "반려 사유")
        val cancelled = fx.cancelApproval(master.headers, listOf(pending, first), "가부킹 취소 사유")
        val held = fx.hold(master.headers, listOf(second, later, unknown), until)

        assertThat(fx.codes(rejected)).containsExactly(first.toString() to "R0006", pending.toString() to null)
        assertThat(fx.codes(cancelled)).containsExactly(pending.toString() to "R0006", first.toString() to null)
        assertThat(fx.codes(held)).containsExactly(second.toString() to null, later.toString() to null, unknown.toString() to "R0017")
        assertThat(listOf(rejected, cancelled, held).map { counts(it) }).containsExactly(1 to 1, 1 to 1, 2 to 1)
        assertThat(listOf(pending, first, second, later).map(fx::statusOf)).containsExactly(
            ReservationStatus.REJECTED,
            ReservationStatus.REJECTED,
            ReservationStatus.APPROVED,
            ReservationStatus.APPROVED,
        )
        assertThat(listOf(second, later).map { fx.snapshot(it).holdExpiresAt?.toInstant() })
            .containsExactly(until.toInstant(), until.toInstant())
    }

    @Test
    fun `가부킹 뒤에 다른 회사의 구역으로 옮겨진 정류장과 직원 구역과 구역이 없는 정류장도 승인된다`() {
        val agency = fx.agency()
        val zone = fx.zone("PARTNER", agency.id, HOME_REGION)
        fx.zone("STAFF", null, RIVAL_REGION)
        val ids = fx.book(agency.id, fx.partner(agency.id).id, fx.stop(HOME_REGION), fx.stop(RIVAL_REGION), fx.stop(EMPTY_REGION))
        fx.removeDistrict(zone, HOME_REGION)
        fx.zone("PARTNER", fx.agency().id, HOME_REGION)

        val response = fx.approve(master.headers, ids)

        assertThat(fx.codes(response).map { it.second }).containsOnlyNulls().hasSize(3)
        assertThat(ids.map(fx::statusOf)).containsOnly(ReservationStatus.APPROVED)
        assertThat(response.body()).doesNotContain("A0057")
    }

    @Test
    fun `승인할 때 등급이 없어진 정류장은 R0015이고 상태와 이력이 그대로다`() {
        val agency = fx.agency()
        val stop = fx.stop()
        val id = fx.book(agency.id, fx.partner(agency.id).id, stop).single()
        fx.removeGrade(stop)
        val before = fx.snapshot(id)

        val codes = fx.codes(fx.approve(master.headers, listOf(id)))

        assertThat(codes).containsExactly(id.toString() to "R0015")
        assertThat(fx.snapshot(id)).isEqualTo(before)
    }

    @Test
    fun `승인은 계약을 보지 않아 희망 시작일이 지난 부킹과 계약이 겹치는 정류장도 승인된다`() {
        val agency = fx.agency()
        val overlapping = fx.stop()
        val (passed, contracted) = fx.book(agency.id, fx.partner(agency.id).id, fx.stop(), overlapping)
        fx.setDesiredStartDate(passed, fx.today().minusDays(5))
        fx.contract(overlapping, fx.startOf(fx.today()), fx.startOf(fx.periodEnd()))

        val codes = fx.codes(fx.approve(master.headers, listOf(passed, contracted)))

        assertThat(codes).containsExactly(passed.toString() to null, contracted.toString() to null)
        assertThat(listOf(passed, contracted).map(fx::statusOf)).containsOnly(ReservationStatus.APPROVED)
    }

    @Test
    fun `지역을 모르는 정류장은 승인된다`() {
        val agency = fx.agency()
        val id = fx.book(agency.id, fx.partner(agency.id).id, fx.stop(region = null)).single()

        val codes = fx.codes(fx.approve(master.headers, listOf(id)))

        assertThat(codes).containsExactly(id.toString() to null)
        assertThat(fx.statusOf(id)).isEqualTo(ReservationStatus.APPROVED)
    }

    @Test
    fun `승인은 거래 중지와 등급 없음인 건만 실패하고 회사가 섞여도 나머지는 승인된다`() {
        val suspended = fx.agency()
        val active = fx.agency()
        val overlapping = fx.stop()
        val ungradedStop = fx.stop()
        val stopped = fx.book(suspended.id, fx.partner(suspended.id).id, fx.stop()).single()
        val (ungraded, contracted, ok) = fx.book(active.id, fx.partner(active.id).id, ungradedStop, overlapping, fx.stop())
        fx.removeGrade(ungradedStop)
        fx.contract(overlapping, fx.startOf(fx.periodStart()), fx.startOf(fx.periodEnd()))
        api.changeAgency(suspended.id, SalesAgencyStatus.INACTIVE)
        val before = listOf(stopped, ungraded).map(fx::snapshot)

        val codes = fx.codes(fx.approve(master.headers, listOf(stopped, ungraded, contracted, ok)))

        assertThat(codes).containsExactly(
            stopped.toString() to "A0063",
            ungraded.toString() to "R0015",
            contracted.toString() to null,
            ok.toString() to null,
        )
        assertThat(listOf(stopped, ungraded).map(fx::snapshot)).isEqualTo(before)
        assertThat(listOf(contracted, ok).map(fx::statusOf)).containsOnly(ReservationStatus.APPROVED)
    }

    @Test
    fun `승인과 반려와 가부킹 취소와 기한 변경은 성공한 건마다 감사 로그가 남고 광고주와 메모와 담당자는 남지 않는다`() {
        val admin = api.admin()
        val agency = fx.agency()
        val advertiser = "advertiser-${UUID.randomUUID()}"
        val memo = "memo-${UUID.randomUUID()}"
        val contact = fx.contact()
        val ungraded = fx.stop()
        val stops = arrayOf(fx.stop(), fx.stop(), ungraded, fx.stop(), fx.stop(), fx.stop())
        val ids = fx.book(agency.id, fx.partner(agency.id).id, *stops, advertiserName = advertiser, memo = memo, contact = contact)
        val (first, second, failing, rejected, cancelled) = ids
        val held = ids[5]
        fx.approveDirectly(cancelled, held)
        fx.removeGrade(ungraded)

        val codes = listOf(
            fx.approve(admin.headers, listOf(first, failing, second), "확인함"),
            fx.reject(admin.headers, listOf(rejected), "반려 사유"),
            fx.cancelApproval(admin.headers, listOf(cancelled), "가부킹 취소 사유"),
            fx.hold(admin.headers, listOf(held), OffsetDateTime.now(KST).plusDays(20)),
        ).flatMap(fx::codes)

        assertThat(codes.map { it.second }).containsExactly(null, "R0015", null, null, null, null)
        val rows = fx.audits(admin.member.id)
        assertThat(rows.map { it.action to it.targetId }).containsExactlyInAnyOrder(
            AuditAction.PARTNER_BOOKING_APPROVE to first.toString(),
            AuditAction.PARTNER_BOOKING_APPROVE to second.toString(),
            AuditAction.PARTNER_BOOKING_REJECT to rejected.toString(),
            AuditAction.PARTNER_BOOKING_CANCEL_APPROVAL to cancelled.toString(),
            AuditAction.PARTNER_BOOKING_HOLD_CHANGE to held.toString(),
        )
        val rejectType = rows.single { it.action == AuditAction.PARTNER_BOOKING_REJECT }.targetType
        assertThat(rows.filter { it.action == AuditAction.PARTNER_BOOKING_APPROVE }.map { it.targetType }).containsOnly(rejectType)
        assertThat(rows.map { it.actorType to it.result }).containsOnly(AuditActorType.ADMIN to AuditResult.SUCCESS)
        assertThat(rows.map { it.detail }).noneMatch { detail ->
            listOf(advertiser, memo, contact.name, contact.phone, contact.email).any { detail.contains(it) }
        }
    }

    @Test
    fun `거래 중지된 회사의 부킹은 계약이 겹친 것까지 모두 승인이 A0063이고 상태와 이력이 그대로다`() {
        val suspended = fx.agency()
        val overlapping = fx.stop()
        val ids = fx.book(suspended.id, fx.partner(suspended.id).id, fx.stop(), overlapping)
        fx.contract(overlapping, fx.startOf(fx.periodStart()), fx.startOf(fx.periodEnd()))
        api.changeAgency(suspended.id, SalesAgencyStatus.INACTIVE)
        val before = ids.map(fx::snapshot)

        val response = fx.approve(master.headers, ids, "확인함")

        assertThat(fx.codes(response)).containsExactly(ids[0].toString() to "A0063", ids[1].toString() to "A0063")
        assertThat(counts(response)).isEqualTo(0 to 2)
        assertThat(ids.map(fx::snapshot)).isEqualTo(before)
    }

    @Test
    fun `거래 중지된 회사의 부킹도 반려와 가부킹 취소와 기한 변경은 된다`() {
        val agency = fx.agency()
        val (pending, toCancel, toHold) = fx.book(agency.id, fx.partner(agency.id).id, fx.stop(), fx.stop(), fx.stop())
        fx.approveDirectly(toCancel, toHold)
        api.changeAgency(agency.id, SalesAgencyStatus.INACTIVE)
        val until = OffsetDateTime.now(KST).plusDays(20).truncatedTo(ChronoUnit.SECONDS)

        val codes = listOf(
            fx.reject(master.headers, listOf(pending), "거래 중지"),
            fx.cancelApproval(master.headers, listOf(toCancel), "거래 중지"),
            fx.hold(master.headers, listOf(toHold), until),
        ).flatMap(fx::codes)

        assertThat(codes).containsExactly(pending.toString() to null, toCancel.toString() to null, toHold.toString() to null)
        assertThat(listOf(pending, toCancel, toHold).map(fx::statusOf))
            .containsExactly(ReservationStatus.REJECTED, ReservationStatus.REJECTED, ReservationStatus.APPROVED)
        assertThat(fx.snapshot(toHold).holdExpiresAt?.toInstant()).isEqualTo(until.toInstant())
    }

    @Test
    fun `거래를 다시 시작하면 승인된다`() {
        val agency = fx.agency()
        val id = fx.book(agency.id, fx.partner(agency.id).id, fx.stop()).single()
        api.changeAgency(agency.id, SalesAgencyStatus.INACTIVE)
        val refused = fx.codes(fx.approve(master.headers, listOf(id)))
        api.changeAgency(agency.id, SalesAgencyStatus.ACTIVE)

        val accepted = fx.codes(fx.approve(master.headers, listOf(id)))

        assertThat(refused to accepted).isEqualTo(listOf(id.toString() to "A0063") to listOf(id.toString() to null))
        assertThat(fx.statusOf(id)).isEqualTo(ReservationStatus.APPROVED)
    }

    @Test
    fun `승인은 한 부킹이 여러 규칙에 걸리면 없음과 상태와 거래 중지와 등급의 순서로 먼저 걸린 코드 하나를 쓴다`() {
        val suspended = fx.agency()
        val active = fx.agency()
        val stops = List(3) { fx.stop() }
        val (approvedThenStopped, stopped) = fx.book(suspended.id, fx.partner(suspended.id).id, stops[0], stops[1])
        val ungraded = fx.book(active.id, fx.partner(active.id).id, stops[2]).single()
        fx.approveDirectly(approvedThenStopped)
        fx.removeGrade(*stops.toTypedArray())
        api.changeAgency(suspended.id, SalesAgencyStatus.INACTIVE)
        val unknown = UUID.randomUUID()

        val codes = fx.codes(fx.approve(master.headers, listOf(unknown, approvedThenStopped, stopped, ungraded)))

        assertThat(codes).containsExactly(
            unknown.toString() to "R0017",
            approvedThenStopped.toString() to "R0006",
            stopped.toString() to "A0063",
            ungraded.toString() to "R0015",
        )
    }

    private fun counts(response: HttpResponse<String>): Pair<Int, Int> =
        api.data(response).let { it.path("successCount").asInt() to it.path("failureCount").asInt() }
}
