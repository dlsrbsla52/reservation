package com.media.bus.app.security

import com.media.bus.app.support.KST
import com.media.bus.app.support.PartnerApiFixture
import com.media.bus.app.support.PartnerApiTestConfig
import com.media.bus.app.support.PartnerBookingAdminFixture
import com.media.bus.app.support.PartnerBookingAdminFixture.Companion.HOME_REGION
import com.media.bus.app.support.TestAgency
import com.media.bus.app.web.BusAppContextTest
import com.media.bus.iam.audit.AuditAction
import com.media.bus.iam.audit.entity.AuditLogTable
import com.media.bus.iam.audit.entity.enumerated.AuditActorType
import com.media.bus.iam.audit.entity.enumerated.AuditResult
import com.media.bus.iam.sales.entity.enums.SalesAgencyStatus
import com.media.bus.reservation.reservation.entity.enums.ReservationStatus
import org.assertj.core.api.Assertions.assertThat
import org.jetbrains.exposed.v1.core.eq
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

/** 부킹 관리의 건별 처리, 승인 규칙(거래 중지·구역·등급·계약), 감사 로그를 실제 요청과 DB(H2)로 확인한다 */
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
    fun `승인은 여러 건 중 일부가 실패해도 나머지를 반영하고 결과를 요청 순서로 돌려준다`() {
        val agency = homeAgency()
        val (first, approved, last) = fx.book(agency.id, fx.partner(agency.id).id, fx.stop(), fx.stop(), fx.stop())
        fx.approveDirectly(approved)
        val unknown = UUID.randomUUID()
        val before = fx.snapshot(approved)

        val response = fx.approve(master.headers, listOf(first, approved, unknown, last), "구역 확인함")

        assertThat(fx.codes(response)).containsExactly(
            first.toString() to null,
            approved.toString() to "R0006",
            unknown.toString() to "R0017",
            last.toString() to null,
        )
        assertThat(fx.outcomes(response).map { it.success to it.hasMessage })
            .containsExactly(true to false, false to true, false to true, true to false)
        assertThat(counts(response)).isEqualTo(2 to 2)
        assertThat(listOf(first, last).map(fx::statusOf)).containsOnly(ReservationStatus.APPROVED)
        assertThat(fx.snapshot(approved)).isEqualTo(before)
    }

    @Test
    fun `반려와 확정 취소와 연장도 건마다 따로 처리하고 결과를 요청 순서로 돌려준다`() {
        val agency = homeAgency()
        val (pending, first, second, later) = fx.book(agency.id, fx.partner(agency.id).id, fx.stop(), fx.stop(), fx.stop(), fx.stop())
        fx.approveDirectly(first, second, later)
        val until = OffsetDateTime.now(KST).plusDays(20).truncatedTo(ChronoUnit.SECONDS)
        fx.setHoldExpiresAt(later, until.plusDays(10))
        val unknown = UUID.randomUUID()

        val rejected = fx.reject(master.headers, listOf(first, pending), "반려 사유")
        val cancelled = fx.cancelApproval(master.headers, listOf(pending, first), "확정 취소 사유")
        val extended = fx.extend(master.headers, listOf(second, later, unknown), until)

        assertThat(fx.codes(rejected)).containsExactly(first.toString() to "R0006", pending.toString() to null)
        assertThat(fx.codes(cancelled)).containsExactly(pending.toString() to "R0006", first.toString() to null)
        assertThat(fx.codes(extended)).containsExactly(second.toString() to null, later.toString() to "R0011", unknown.toString() to "R0017")
        assertThat(listOf(rejected, cancelled, extended).map { counts(it) }).containsExactly(1 to 1, 1 to 1, 1 to 2)
        assertThat(listOf(pending, first, second, later).map(fx::statusOf)).containsExactly(
            ReservationStatus.REJECTED,
            ReservationStatus.REJECTED,
            ReservationStatus.APPROVED,
            ReservationStatus.APPROVED,
        )
        assertThat(listOf(second, later).map { fx.snapshot(it).holdExpiresAt?.toInstant() })
            .containsExactly(until.toInstant(), until.plusDays(10).toInstant())
    }

    @Test
    fun `가부킹 뒤에 다른 회사의 구역으로 옮겨진 정류장은 승인이 A0057이고 상태와 이력이 그대로다`() {
        val agency = fx.agency()
        val zone = fx.zone("PARTNER", agency.id, HOME_REGION)
        val moved = fx.book(agency.id, fx.partner(agency.id).id, fx.stop(HOME_REGION)).single()
        fx.removeDistrict(zone, HOME_REGION)
        fx.zone("PARTNER", fx.agency().id, HOME_REGION)
        val before = fx.snapshot(moved)

        val codes = fx.codes(fx.approve(master.headers, listOf(moved)))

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
        val before = listOf(noZone, staff).map(fx::snapshot)

        val codes = fx.codes(fx.approve(master.headers, listOf(noZone, staff, common)))

        assertThat(codes).containsExactly(noZone.toString() to "A0057", staff.toString() to "A0057", common.toString() to null)
        assertThat(listOf(noZone, staff).map(fx::snapshot)).isEqualTo(before)
        assertThat(fx.statusOf(common)).isEqualTo(ReservationStatus.APPROVED)
    }

    @Test
    fun `승인할 때 등급이 없어진 정류장은 R0015이고 상태와 이력이 그대로다`() {
        val agency = homeAgency()
        val stop = fx.stop()
        val id = fx.book(agency.id, fx.partner(agency.id).id, stop).single()
        fx.removeGrade(stop)
        val before = fx.snapshot(id)

        val codes = fx.codes(fx.approve(master.headers, listOf(id)))

        assertThat(codes).containsExactly(id.toString() to "R0015")
        assertThat(fx.snapshot(id)).isEqualTo(before)
    }

    @Test
    fun `희망 시작일 0시 뒤에 끝나는 계약이 있으면 승인이 R0008이고 그 시각에 끝나는 계약은 막지 않는다`() {
        val agency = homeAgency()
        val startDate = fx.today().plusDays(30)
        val (atStart, afterStart) = List(2) { fx.stop() }
        val ids = fx.book(agency.id, fx.partner(agency.id).id, atStart, afterStart, startDate = startDate)
        val start = fx.startOf(startDate)
        fx.contract(atStart, start.minusDays(60), start)
        fx.contract(afterStart, start.minusDays(60), start.plusSeconds(1))
        val before = fx.snapshot(ids[1])

        val codes = fx.codes(fx.approve(master.headers, ids))

        assertThat(codes).containsExactly(ids[0].toString() to null, ids[1].toString() to "R0008")
        assertThat(fx.snapshot(ids[1])).isEqualTo(before)
    }

    @Test
    fun `아직 시작하지 않은 계약도 희망 시작일 뒤에 끝나면 승인이 R0008이다`() {
        val agency = homeAgency()
        val startDate = fx.today().plusDays(30)
        val stop = fx.stop()
        val id = fx.book(agency.id, fx.partner(agency.id).id, stop, startDate = startDate).single()
        val start = fx.startOf(startDate)
        fx.contract(stop, start.plusDays(30), start.plusDays(90))

        val codes = fx.codes(fx.approve(master.headers, listOf(id)))

        assertThat(codes).containsExactly(id.toString() to "R0008")
        assertThat(fx.statusOf(id)).isEqualTo(ReservationStatus.PENDING)
    }

    @Test
    fun `희망 시작일이 지난 부킹은 희망 시작일 대신 오늘 0시 뒤에 끝나는 계약이 있는지 본다`() {
        val agency = homeAgency()
        val stops = List(3) { fx.stop() }
        val ids = fx.book(agency.id, fx.partner(agency.id).id, *stops.toTypedArray())
        ids.forEach { fx.setDesiredStartDate(it, fx.today().minusDays(5)) }
        val today = fx.startOf(fx.today())
        fx.contract(stops[0], today.minusDays(60), today.minusDays(1))
        fx.contract(stops[1], today.minusDays(60), today)
        fx.contract(stops[2], today.minusDays(60), today.plusSeconds(1))

        val codes = fx.codes(fx.approve(master.headers, ids))

        assertThat(codes).containsExactly(ids[0].toString() to null, ids[1].toString() to null, ids[2].toString() to "R0008")
    }

    @Test
    fun `지역을 모르는 정류장은 승인된다`() {
        val agency = homeAgency()
        val id = fx.book(agency.id, fx.partner(agency.id).id, fx.stop(region = null)).single()

        val codes = fx.codes(fx.approve(master.headers, listOf(id)))

        assertThat(codes).containsExactly(id.toString() to null)
        assertThat(fx.statusOf(id)).isEqualTo(ReservationStatus.APPROVED)
    }

    @Test
    fun `네 동작이 성공한 건마다 감사 로그가 남고 실패한 건과 광고주 이름과 메모는 남지 않는다`() {
        val admin = api.admin()
        val agency = homeAgency()
        val advertiser = "advertiser-${UUID.randomUUID()}"
        val memo = "memo-${UUID.randomUUID()}"
        val ungraded = fx.stop()
        val stops = arrayOf(fx.stop(), ungraded, fx.stop(), fx.stop(), fx.stop(), fx.stop())
        val ids = fx.book(agency.id, fx.partner(agency.id).id, *stops, advertiserName = advertiser, memo = memo)
        val (first, failing, second, rejected, cancelled) = ids
        val extended = ids[5]
        fx.approveDirectly(cancelled, extended)
        fx.removeGrade(ungraded)

        val codes = listOf(
            fx.approve(admin.headers, listOf(first, failing, second), "구역 확인함"),
            fx.reject(admin.headers, listOf(rejected), "반려 사유"),
            fx.cancelApproval(admin.headers, listOf(cancelled), "확정 취소 사유"),
            fx.extend(admin.headers, listOf(extended), OffsetDateTime.now(KST).plusDays(20)),
        ).flatMap(fx::codes)

        assertThat(codes.map { it.second }).containsExactly(null, "R0015", null, null, null, null)
        val rows = api.auditRows { AuditLogTable.actorId eq admin.member.id.toString() }
        assertThat(rows.map { it.action to it.targetId }).containsExactlyInAnyOrder(
            AuditAction.PARTNER_BOOKING_APPROVE to first.toString(),
            AuditAction.PARTNER_BOOKING_APPROVE to second.toString(),
            AuditAction.PARTNER_BOOKING_REJECT to rejected.toString(),
            AuditAction.PARTNER_BOOKING_CANCEL_APPROVAL to cancelled.toString(),
            AuditAction.PARTNER_BOOKING_EXTEND to extended.toString(),
        )
        assertThat(rows.map { it.actorType to it.result }).containsOnly(AuditActorType.ADMIN to AuditResult.SUCCESS)
        assertThat(rows.map { it.detail }).noneMatch { it.contains(advertiser) || it.contains(memo) }
    }

    @Test
    fun `거래 중지된 회사의 부킹은 승인이 건별 A0063이고 상태와 이력이 그대로다`() {
        val suspended = homeAgency()
        val active = fx.agency().also { fx.zone("PARTNER", it.id, RIVAL_REGION) }
        val stopped = fx.book(suspended.id, fx.partner(suspended.id).id, fx.stop()).single()
        val running = fx.book(active.id, fx.partner(active.id).id, fx.stop(RIVAL_REGION)).single()
        api.changeAgency(suspended.id, SalesAgencyStatus.INACTIVE)
        val before = fx.snapshot(stopped)

        val codes = fx.codes(fx.approve(master.headers, listOf(stopped, running), "구역 확인함"))

        assertThat(codes).containsExactly(stopped.toString() to "A0063", running.toString() to null)
        assertThat(fx.snapshot(stopped)).isEqualTo(before)
        assertThat(fx.statusOf(running)).isEqualTo(ReservationStatus.APPROVED)
    }

    @Test
    fun `거래 중지된 회사의 부킹도 반려와 확정 취소와 연장은 된다`() {
        val agency = homeAgency()
        val (pending, toCancel, toExtend) = fx.book(agency.id, fx.partner(agency.id).id, fx.stop(), fx.stop(), fx.stop())
        fx.approveDirectly(toCancel, toExtend)
        api.changeAgency(agency.id, SalesAgencyStatus.INACTIVE)
        val until = OffsetDateTime.now(KST).plusDays(20).truncatedTo(ChronoUnit.SECONDS)

        val codes = listOf(
            fx.reject(master.headers, listOf(pending), "거래 중지"),
            fx.cancelApproval(master.headers, listOf(toCancel), "거래 중지"),
            fx.extend(master.headers, listOf(toExtend), until),
        ).flatMap(fx::codes)

        assertThat(codes).containsExactly(pending.toString() to null, toCancel.toString() to null, toExtend.toString() to null)
        assertThat(listOf(pending, toCancel, toExtend).map(fx::statusOf))
            .containsExactly(ReservationStatus.REJECTED, ReservationStatus.REJECTED, ReservationStatus.APPROVED)
        assertThat(fx.snapshot(toExtend).holdExpiresAt?.toInstant()).isEqualTo(until.toInstant())
    }

    @Test
    fun `거래를 다시 시작하면 승인된다`() {
        val agency = homeAgency()
        val id = fx.book(agency.id, fx.partner(agency.id).id, fx.stop()).single()
        api.changeAgency(agency.id, SalesAgencyStatus.INACTIVE)
        val refused = fx.codes(fx.approve(master.headers, listOf(id)))
        api.changeAgency(agency.id, SalesAgencyStatus.ACTIVE)

        val accepted = fx.codes(fx.approve(master.headers, listOf(id)))

        assertThat(refused + accepted).containsExactly(id.toString() to "A0063", id.toString() to null)
        assertThat(fx.statusOf(id)).isEqualTo(ReservationStatus.APPROVED)
    }

    @Test
    fun `승인 규칙은 거래 중지와 구역과 등급의 순서로 먼저 걸린 코드를 쓴다`() {
        val suspended = fx.agency()
        val active = fx.agency().also { fx.zone("PARTNER", it.id, HOME_REGION) }
        fx.zone("PARTNER", fx.agency().id, RIVAL_REGION)
        val stops = arrayOf(fx.stop(RIVAL_REGION), fx.stop(RIVAL_REGION), fx.stop(HOME_REGION))
        val stopped = fx.book(suspended.id, fx.partner(suspended.id).id, stops[0]).single()
        val (otherZone, ungraded) = fx.book(active.id, fx.partner(active.id).id, stops[1], stops[2])
        fx.removeGrade(*stops)
        api.changeAgency(suspended.id, SalesAgencyStatus.INACTIVE)

        val codes = fx.codes(fx.approve(master.headers, listOf(stopped, otherZone, ungraded)))

        assertThat(codes).containsExactly(stopped.toString() to "A0063", otherZone.toString() to "A0057", ungraded.toString() to "R0015")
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
