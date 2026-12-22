package com.media.bus.app.security

import com.media.bus.app.support.KST
import com.media.bus.app.support.PartnerApiFixture
import com.media.bus.app.support.PartnerApiTestConfig
import com.media.bus.app.support.PartnerBookingAdminFixture
import com.media.bus.app.support.PartnerBookingAdminFixture.Companion.HOME_REGION
import com.media.bus.app.support.TestAgency
import com.media.bus.app.web.BusAppContextTest
import com.media.bus.iam.audit.AuditAction
import com.media.bus.iam.audit.AuditTargetType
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

/** 부킹 관리의 전체 승인과 건별 처리, 승인 규칙(거래 중지·구역·등급·계약), 감사 로그를 실제 요청과 DB(H2)로 확인한다 */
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
    fun `승인은 하나라도 걸리면 아무것도 승인하지 않고 걸린 건을 모두 요청 순서로 돌려준다`() {
        val agency = homeAgency()
        val (first, approved, last) = fx.book(agency.id, fx.partner(agency.id).id, fx.stop(), fx.stop(), fx.stop())
        fx.approveDirectly(approved)
        val unknown = UUID.randomUUID()
        val before = listOf(first, approved, last).map(fx::snapshot)

        val reply = fx.reply(fx.approve(master.headers, listOf(first, approved, unknown, last), "구역 확인함"))

        assertThat(reply.approved to reply.approvalGroupId).isEqualTo(false to null)
        assertThat(reply.failures.map { Triple(it.bookingId, it.errorCode, it.hasMessage) }).containsExactly(
            Triple(approved.toString(), "R0006", true),
            Triple(unknown.toString(), "R0017", true),
        )
        assertThat(listOf(first, approved, last).map(fx::snapshot)).isEqualTo(before)
        assertThat(fx.groupCount(agency.id)).isEqualTo(1L)
        assertThat(fx.audits(master.member.id)).isEmpty()
        fx.approvedGroup(fx.approve(master.headers, listOf(first, last)))
        assertThat(listOf(first, last).map(fx::statusOf)).containsOnly(ReservationStatus.APPROVED)
    }

    @Test
    fun `반려와 가부킹 취소와 기한 변경은 건마다 따로 처리하고 결과를 요청 순서로 돌려준다`() {
        val agency = homeAgency()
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
    fun `가부킹 뒤에 다른 회사의 구역으로 옮겨진 정류장은 승인이 A0057이고 상태와 이력이 그대로다`() {
        val agency = fx.agency()
        val zone = fx.zone("PARTNER", agency.id, HOME_REGION)
        val moved = fx.book(agency.id, fx.partner(agency.id).id, fx.stop(HOME_REGION)).single()
        fx.removeDistrict(zone, HOME_REGION)
        fx.zone("PARTNER", fx.agency().id, HOME_REGION)
        val before = fx.snapshot(moved)

        val codes = fx.failureCodes(fx.approve(master.headers, listOf(moved)))

        assertThat(codes).containsExactly(moved.toString() to "A0057")
        assertThat(fx.snapshot(moved)).isEqualTo(before)
    }

    @Test
    fun `구역이 없거나 직원 구역인 정류장은 승인이 A0057이고 공통 구역인 정류장은 승인된다`() {
        val agency = fx.agency()
        fx.zone("STAFF", null, RIVAL_REGION)
        fx.zone("COMMON", null, EMPTY_REGION)
        val (noZone, staff, common) = fx.book(
            agency.id,
            fx.partner(agency.id).id,
            fx.stop(HOME_REGION),
            fx.stop(RIVAL_REGION),
            fx.stop(EMPTY_REGION),
        )
        val before = listOf(noZone, staff, common).map(fx::snapshot)

        val codes = fx.failureCodes(fx.approve(master.headers, listOf(noZone, staff, common)))

        assertThat(codes).containsExactly(noZone.toString() to "A0057", staff.toString() to "A0057")
        assertThat(listOf(noZone, staff, common).map(fx::snapshot)).isEqualTo(before)
        fx.approvedGroup(fx.approve(master.headers, listOf(common)))
        assertThat(fx.statusOf(common)).isEqualTo(ReservationStatus.APPROVED)
    }

    @Test
    fun `승인할 때 등급이 없어진 정류장은 R0015이고 상태와 이력이 그대로다`() {
        val agency = homeAgency()
        val stop = fx.stop()
        val id = fx.book(agency.id, fx.partner(agency.id).id, stop).single()
        fx.removeGrade(stop)
        val before = fx.snapshot(id)

        val codes = fx.failureCodes(fx.approve(master.headers, listOf(id)))

        assertThat(codes).containsExactly(id.toString() to "R0015")
        assertThat(fx.snapshot(id)).isEqualTo(before)
    }

    @Test
    fun `승인 기간은 희망 시작일과 달라도 되고 희망 시작일이 지난 부킹도 승인된다`() {
        val agency = homeAgency()
        val (later, passed) = fx.book(agency.id, fx.partner(agency.id).id, fx.stop(), fx.stop())
        fx.setDesiredStartDate(passed, fx.today().minusDays(5))
        val start = fx.today().plusDays(3)

        val group = fx.approvedGroup(fx.approve(master.headers, listOf(later, passed), start = start, end = start.plusDays(10)))

        assertThat(listOf(later, passed).map(fx::statusOf)).containsOnly(ReservationStatus.APPROVED)
        assertThat(fx.groupRow(group).contractStartDate to fx.groupRow(group).contractEndDate).isEqualTo(start to start.plusDays(10))
    }

    @Test
    fun `지역을 모르는 정류장은 승인된다`() {
        val agency = homeAgency()
        val id = fx.book(agency.id, fx.partner(agency.id).id, fx.stop(region = null)).single()

        fx.approvedGroup(fx.approve(master.headers, listOf(id)))

        assertThat(fx.statusOf(id)).isEqualTo(ReservationStatus.APPROVED)
    }

    @Test
    fun `걸린 건이 여럿이면 구역과 등급과 계약 겹침처럼 종류가 달라도 모두 돌려준다`() {
        val agency = homeAgency()
        fx.zone("PARTNER", fx.agency().id, RIVAL_REGION)
        val overlapping = fx.stop()
        val ungraded = fx.stop()
        val ids = fx.book(agency.id, fx.partner(agency.id).id, fx.stop(RIVAL_REGION), fx.stop(), overlapping, ungraded)
        fx.removeGrade(ungraded)
        fx.contract(overlapping, fx.startOf(fx.periodStart()), fx.startOf(fx.periodEnd()))
        val before = ids.map(fx::snapshot)

        val codes = fx.failureCodes(fx.approve(master.headers, ids))

        assertThat(codes).containsExactly(ids[0].toString() to "A0057", ids[2].toString() to "R0008", ids[3].toString() to "R0015")
        assertThat(ids.map(fx::snapshot)).isEqualTo(before)
        assertThat(fx.groupCount(agency.id)).isZero()
    }

    @Test
    fun `승인은 한 번에 감사 로그 한 줄이고 반려와 가부킹 취소와 기한 변경은 성공한 건마다 남으며 개인정보는 남지 않는다`() {
        val admin = api.admin()
        val agency = homeAgency()
        val advertiser = "advertiser-${UUID.randomUUID()}"
        val memo = "memo-${UUID.randomUUID()}"
        val target = fx.target()
        val ungraded = fx.stop()
        val stops = arrayOf(fx.stop(), fx.stop(), ungraded, fx.stop(), fx.stop(), fx.stop())
        val ids = fx.book(agency.id, fx.partner(agency.id).id, *stops, advertiserName = advertiser, memo = memo)
        val (first, second, failing, rejected, cancelled) = ids
        val held = ids[5]
        fx.approveDirectly(cancelled, held)
        fx.removeGrade(ungraded)

        val group = fx.approvedGroup(fx.approve(admin.headers, listOf(first, second), "구역 확인함", targetId = target.id))
        val refused = fx.failureCodes(fx.approve(admin.headers, listOf(failing), targetId = target.id))
        val codes = listOf(
            fx.reject(admin.headers, listOf(rejected), "반려 사유"),
            fx.cancelApproval(admin.headers, listOf(cancelled), "가부킹 취소 사유"),
            fx.hold(admin.headers, listOf(held), OffsetDateTime.now(KST).plusDays(20)),
        ).flatMap(fx::codes)

        assertThat(refused).containsExactly(failing.toString() to "R0015")
        assertThat(codes.map { it.second }).containsExactly(null, null, null)
        val rows = fx.audits(admin.member.id)
        assertThat(rows.map { it.action to it.targetId }).containsExactlyInAnyOrder(
            AuditAction.PARTNER_BOOKING_APPROVE to group.toString(),
            AuditAction.PARTNER_BOOKING_REJECT to rejected.toString(),
            AuditAction.PARTNER_BOOKING_CANCEL_APPROVAL to cancelled.toString(),
            AuditAction.PARTNER_BOOKING_HOLD_CHANGE to held.toString(),
        )
        val approval = rows.single { it.action == AuditAction.PARTNER_BOOKING_APPROVE }
        assertThat(approval.targetType).isEqualTo(AuditTargetType.BOOKING_APPROVAL_GROUP)
        assertThat(approval.detail).contains(first.toString(), second.toString(), target.id.toString())
        assertThat(rows.map { it.actorType to it.result }).containsOnly(AuditActorType.ADMIN to AuditResult.SUCCESS)
        assertThat(rows.map { it.detail }).noneMatch { detail ->
            listOf(advertiser, memo, target.name, target.businessNo, target.address, target.memo).any { detail.contains(it) }
        }
    }

    @Test
    fun `거래 중지된 회사의 부킹은 계약이 겹친 것까지 모두 승인이 A0063이고 상태와 이력이 그대로다`() {
        val suspended = homeAgency()
        val overlapping = fx.stop()
        val ids = fx.book(suspended.id, fx.partner(suspended.id).id, fx.stop(), overlapping)
        fx.contract(overlapping, fx.startOf(fx.periodStart()), fx.startOf(fx.periodEnd()))
        api.changeAgency(suspended.id, SalesAgencyStatus.INACTIVE)
        val before = ids.map(fx::snapshot)

        val reply = fx.reply(fx.approve(master.headers, ids, "구역 확인함"))

        assertThat(reply.approved).isFalse()
        assertThat(reply.failures.map { Triple(it.bookingId, it.errorCode, it.conflicts) }).containsExactly(
            Triple(ids[0].toString(), "A0063", emptyList()),
            Triple(ids[1].toString(), "A0063", emptyList()),
        )
        assertThat(ids.map(fx::snapshot)).isEqualTo(before)
        assertThat(fx.groupCount(suspended.id)).isZero()
    }

    @Test
    fun `거래 중지된 회사의 부킹도 반려와 가부킹 취소와 기한 변경은 된다`() {
        val agency = homeAgency()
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
        val agency = homeAgency()
        val id = fx.book(agency.id, fx.partner(agency.id).id, fx.stop()).single()
        api.changeAgency(agency.id, SalesAgencyStatus.INACTIVE)
        val refused = fx.failureCodes(fx.approve(master.headers, listOf(id)))
        api.changeAgency(agency.id, SalesAgencyStatus.ACTIVE)

        fx.approvedGroup(fx.approve(master.headers, listOf(id)))

        assertThat(refused).containsExactly(id.toString() to "A0063")
        assertThat(fx.statusOf(id)).isEqualTo(ReservationStatus.APPROVED)
    }

    @Test
    fun `한 부킹이 여러 규칙에 걸리면 없음과 상태와 거래 중지와 구역과 등급과 계약 겹침의 순서로 먼저 걸린 코드 하나를 쓴다`() {
        fx.zone("PARTNER", fx.agency().id, RIVAL_REGION)
        val suspended = fx.agency()
        val active = homeAgency()
        val everything = Array(2) { fx.stop(RIVAL_REGION) }
        val ungradedOverlap = fx.stop()
        val overlapOnly = fx.stop()
        val (stopped, approvedThenStopped) = fx.book(suspended.id, fx.partner(suspended.id).id, everything[0], fx.stop())
        val (otherZone, ungraded, overlapping) = fx.book(active.id, fx.partner(active.id).id, everything[1], ungradedOverlap, overlapOnly)
        fx.approveDirectly(approvedThenStopped)
        fx.removeGrade(*everything, ungradedOverlap)
        listOf(everything[0], everything[1], ungradedOverlap, overlapOnly)
            .forEach { fx.contract(it, fx.startOf(fx.periodStart()), fx.startOf(fx.periodEnd())) }
        api.changeAgency(suspended.id, SalesAgencyStatus.INACTIVE)
        val unknown = UUID.randomUUID()

        val suspendedCodes = fx.failureCodes(fx.approve(master.headers, listOf(unknown, approvedThenStopped, stopped)))
        val activeCodes = fx.failureCodes(fx.approve(master.headers, listOf(otherZone, ungraded, overlapping)))

        assertThat(suspendedCodes).containsExactly(
            unknown.toString() to "R0017",
            approvedThenStopped.toString() to "R0006",
            stopped.toString() to "A0063",
        )
        assertThat(activeCodes).containsExactly(
            otherZone.toString() to "A0057",
            ungraded.toString() to "R0015",
            overlapping.toString() to "R0008",
        )
    }

    /** 정류장 기본 지역이 판매 구역인 회사 */
    private fun homeAgency(): TestAgency = fx.agency().also { fx.zone("PARTNER", it.id, HOME_REGION) }

    private fun counts(response: HttpResponse<String>): Pair<Int, Int> =
        api.data(response).let { it.path("successCount").asInt() to it.path("failureCount").asInt() }

    companion object {

        private const val RIVAL_REGION = "41110"
        private const val EMPTY_REGION = "11140"
    }
}
