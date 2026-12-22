package com.media.bus.app.security

import com.media.bus.app.support.ApprovalConflictView
import com.media.bus.app.support.GroupRow
import com.media.bus.app.support.PartnerApiFixture
import com.media.bus.app.support.PartnerApiTestConfig
import com.media.bus.app.support.PartnerBookingAdminFixture
import com.media.bus.app.support.PartnerBookingAdminFixture.Companion.HOME_REGION
import com.media.bus.app.support.TestAgency
import com.media.bus.app.web.BusAppContextTest
import com.media.bus.iam.audit.AuditAction
import com.media.bus.iam.audit.AuditTargetType
import com.media.bus.iam.sales.entity.enums.SalesAgencyStatus
import com.media.bus.reservation.booking.entity.enums.BookingAction
import com.media.bus.reservation.contract.entity.enums.ContractStatus
import com.media.bus.reservation.contracttarget.entity.enums.ContractTargetStatus
import com.media.bus.reservation.reservation.entity.enums.ReservationStatus
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.context.ApplicationContext
import org.springframework.context.annotation.Import
import java.time.LocalDate
import java.util.*

/** 승인 그룹, 승인 기간과 계약 겹침, 미리 확인, 요청 전체의 거절, 승인 정보 수정을 실제 요청과 DB(H2)로 확인한다 */
@BusAppContextTest
@Import(PartnerApiTestConfig::class)
@DisplayName("부킹 관리 승인")
class AdminPartnerBookingApprovalSpecTest {

    @Autowired
    private lateinit var api: PartnerApiFixture

    @Autowired
    private lateinit var context: ApplicationContext

    private val fx by lazy { PartnerBookingAdminFixture(api, context) }

    @BeforeEach
    fun setUp() = fx.prepare()

    @Test
    fun `세 건을 승인하면 승인 그룹 하나에 모두 들어가고 이력은 부킹마다 한 줄이고 감사 로그는 그룹으로 한 줄이다`() {
        val admin = api.admin()
        val agency = homeAgency()
        val target = fx.target()
        val ids = fx.book(agency.id, fx.partner(agency.id).id, fx.stop(), fx.stop(), fx.stop())
        val start = fx.periodStart()
        val end = fx.periodEnd()

        val group = fx.approvedGroup(fx.approve(admin.headers, ids, "구역 확인함", start, end, target.id))

        assertThat(ids.map(fx::snapshot).map { Triple(it.status, it.approvalGroupId, it.historyCount) })
            .containsOnly(Triple(ReservationStatus.APPROVED, group, 2L))
        assertThat(ids.map { fx.actionsOf(it).last() }).containsOnly(BookingAction.APPROVED)
        assertThat(fx.groupRow(group)).isEqualTo(GroupRow(agency.id, target.id, start, end, admin.member.id, "구역 확인함", null))
        assertThat(fx.groupCount(agency.id)).isEqualTo(1L)
        val listed = fx.items(api.send("GET", "${PartnerBookingAdminFixture.BOOKING_PATH}?approvalGroupId=$group", admin.headers))
        assertThat(listed.map { it.path("bookingId").asString() }).containsExactlyInAnyOrderElementsOf(ids.map(UUID::toString))
        assertThat(listed.map { it.path("approval").path("groupId").asString() }).containsOnly(group.toString())
        val audit = fx.audits(admin.member.id).single()
        assertThat(listOf(audit.action, audit.targetType, audit.targetId))
            .containsExactly(AuditAction.PARTNER_BOOKING_APPROVE, AuditTargetType.BOOKING_APPROVAL_GROUP, group.toString())
        assertThat(audit.detail).contains(*ids.map(UUID::toString).toTypedArray(), target.id.toString())
    }

    @Test
    fun `계약이 승인 시작일 0시에 끝나거나 종료일 다음 날 0시에 시작하면 승인되고 1초라도 겹치면 막는다`() {
        val admin = api.admin()
        val agency = homeAgency()
        val stops = List(8) { fx.stop() }
        val ids = fx.book(agency.id, fx.partner(agency.id).id, *stops.toTypedArray())
        val start = fx.startOf(fx.periodStart())
        val nextDay = fx.startOf(fx.periodEnd().plusDays(1))
        fx.contract(stops[0], start.minusDays(60), start)
        fx.contract(stops[1], start.minusDays(60), start.plusSeconds(1))
        fx.contract(stops[2], nextDay, nextDay.plusDays(60))
        fx.contract(stops[3], nextDay.minusSeconds(1), nextDay.plusDays(60))
        fx.contract(stops[4], nextDay.plusDays(30), nextDay.plusDays(90))
        fx.contract(stops[5], start, nextDay, ContractStatus.CANCELLED)
        fx.contract(stops[6], start, nextDay, ContractStatus.EXPIRED)
        fx.contract(stops[7], start.plusDays(1), start.plusDays(2), ContractStatus.PENDING)
        val before = ids.map(fx::snapshot)

        val refused = fx.failureCodes(fx.approve(admin.headers, ids))
        val unchanged = ids.map(fx::snapshot)
        val allowed = listOf(ids[0], ids[2], ids[4], ids[5], ids[6])
        val group = fx.approvedGroup(fx.approve(admin.headers, allowed))

        assertThat(refused).containsExactly(ids[1].toString() to "R0008", ids[3].toString() to "R0008", ids[7].toString() to "R0008")
        assertThat(unchanged).isEqualTo(before)
        assertThat(allowed.map { fx.snapshot(it).approvalGroupId }).containsOnly(group)
    }

    @Test
    fun `겹친 계약마다 계약자와 시작일과 종료 일시 1초 전의 날짜를 정류장 이름과 함께 돌려준다`() {
        val agency = homeAgency()
        val (twice, once, free) = List(3) { fx.stop() }
        val ids = fx.book(agency.id, fx.partner(agency.id).id, twice, once, free)
        val startDate = fx.periodStart()
        val endDate = fx.periodEnd()
        val start = fx.startOf(startDate)
        val member = fx.namedMember("계약회원")
        val earlier = fx.contract(twice, start.minusDays(10), start.plusDays(5), memberId = member)
        val later = fx.contract(twice, start.plusDays(20), fx.startOf(endDate.plusDays(30)).plusHours(12), name = "테스트 계약 둘")
        val whole = fx.contract(once, start, fx.startOf(endDate.plusDays(1)), name = "테스트 계약 셋")

        val reply = fx.reply(fx.approve(api.admin().headers, ids))

        assertThat(reply.approved).isFalse()
        assertThat(reply.failures.map { Triple(it.bookingId, it.errorCode, it.stopName) }).containsExactly(
            Triple(ids[0].toString(), "R0008", twice.stop.name),
            Triple(ids[1].toString(), "R0008", once.stop.name),
        )
        assertThat(reply.failures.map { it.hasMessage }).containsOnly(true)
        assertThat(reply.failures[0].conflicts).containsExactlyInAnyOrder(
            ApprovalConflictView(earlier.toString(), "계약회원", startDate.minusDays(10).toString(), startDate.plusDays(4).toString()),
            ApprovalConflictView(later.toString(), "테스트 계약 둘", startDate.plusDays(20).toString(), endDate.plusDays(30).toString()),
        )
        assertThat(reply.failures[1].conflicts).containsExactly(
            ApprovalConflictView(whole.toString(), "테스트 계약 셋", startDate.toString(), endDate.toString()),
        )
    }

    @Test
    fun `미리 확인은 아무것도 저장하지 않고 승인과 같은 결과를 준다`() {
        val admin = api.admin()
        val agency = homeAgency()
        fx.zone("PARTNER", fx.agency().id, RIVAL_REGION)
        val overlapping = fx.stop()
        val (ok, otherZone, conflict) = fx.book(agency.id, fx.partner(agency.id).id, fx.stop(), fx.stop(RIVAL_REGION), overlapping)
        fx.contract(overlapping, fx.startOf(fx.periodStart()).plusDays(3), fx.startOf(fx.periodStart()).plusDays(40))
        val before = listOf(ok, otherZone, conflict).map(fx::snapshot)

        val checkedFailing = fx.reply(fx.check(admin.headers, listOf(ok, otherZone, conflict)))
        val checkedPassing = fx.reply(fx.check(admin.headers, listOf(ok)))
        val savedNothing = listOf(ok, otherZone, conflict).map(fx::snapshot)
        val approvedFailing = fx.reply(fx.approve(admin.headers, listOf(ok, otherZone, conflict)))

        assertThat(checkedFailing.approved to checkedFailing.approvalGroupId).isEqualTo(false to null)
        assertThat(checkedFailing.failures.map { it.bookingId to it.errorCode })
            .containsExactly(otherZone.toString() to "A0057", conflict.toString() to "R0008")
        assertThat(checkedFailing.failures).isEqualTo(approvedFailing.failures)
        assertThat(checkedPassing.approved to checkedPassing.approvalGroupId).isEqualTo(true to null)
        assertThat(checkedPassing.failures).isEmpty()
        assertThat(savedNothing).isEqualTo(before)
        assertThat(fx.groupCount(agency.id)).isZero()
        assertThat(fx.audits(admin.member.id)).isEmpty()
    }

    @Test
    fun `미리 확인 뒤에 계약이 생기면 승인이 거절한다`() {
        val admin = api.admin()
        val agency = homeAgency()
        val stop = fx.stop()
        val id = fx.book(agency.id, fx.partner(agency.id).id, stop).single()
        val checked = fx.reply(fx.check(admin.headers, listOf(id)))
        fx.contract(stop, fx.startOf(fx.periodStart()), fx.startOf(fx.periodEnd()))

        val codes = fx.failureCodes(fx.approve(admin.headers, listOf(id)))

        assertThat(checked.approved).isTrue()
        assertThat(codes).containsExactly(id.toString() to "R0008")
        assertThat(fx.snapshot(id).status to fx.snapshot(id).approvalGroupId).isEqualTo(ReservationStatus.PENDING to null)
    }

    @ParameterizedTest
    @ValueSource(strings = ["approve", "approve/check"])
    fun `시작일이 오늘이고 종료일이 시작일과 같으면 받는다`(action: String) {
        val agency = homeAgency()
        val id = fx.book(agency.id, fx.partner(agency.id).id, fx.stop()).single()
        val today = fx.today()

        val reply = fx.reply(fx.process(api.admin().headers, action, fx.approvalBody(listOf(id), today, today, fx.defaultTarget.id)))

        assertThat(reply.approved to reply.failures).isEqualTo(true to emptyList<Any>())
    }

    @ParameterizedTest
    @ValueSource(strings = ["approve", "approve/check"])
    fun `기간과 계약 대상과 회사가 어긋난 승인 요청은 요청 전체를 거절하고 아무것도 저장하지 않는다`(action: String) {
        val admin = api.admin()
        val agency = homeAgency()
        val another = fx.agency()
        val mine = fx.book(agency.id, fx.partner(agency.id).id, fx.stop()).single()
        val theirs = fx.book(another.id, fx.partner(another.id).id, fx.stop()).single()
        val today = fx.today()
        val start = fx.periodStart()
        val inactive = fx.target(ContractTargetStatus.INACTIVE)
        val before = listOf(mine, theirs).map(fx::snapshot)
        fun send(
            ids: List<UUID>,
            from: LocalDate?,
            to: LocalDate?,
            target: UUID?,
        ) = fx.process(admin.headers, action, fx.approvalBody(ids, from, to, target))

        val rejected = listOf(
            send(listOf(mine), today.minusDays(1), today, fx.defaultTarget.id),
            send(listOf(mine), start, start.minusDays(1), fx.defaultTarget.id),
            send(listOf(mine), null, start, fx.defaultTarget.id),
            send(listOf(mine), start, null, fx.defaultTarget.id),
            send(listOf(mine), start, start, null),
            send(listOf(mine), start, start, UUID.randomUUID()),
            send(listOf(mine), start, start, inactive.id),
            send(listOf(mine, theirs), start, start, fx.defaultTarget.id),
            send(listOf(mine, UUID.randomUUID(), theirs), start, start, fx.defaultTarget.id),
        ).map { it.statusCode() to api.code(it) }

        assertThat(rejected).containsExactly(
            400 to "00260",
            400 to "00260",
            400 to "00260",
            400 to "00260",
            400 to "00260",
            404 to "R0018",
            409 to "R0019",
            400 to "R0021",
            400 to "R0021",
        )
        assertThat(listOf(mine, theirs).map(fx::snapshot)).isEqualTo(before)
        assertThat(fx.groupCount(agency.id) + fx.groupCount(another.id)).isZero()
        assertThat(fx.audits(admin.member.id)).isEmpty()
    }

    @Test
    fun `승인한 부킹 셋 중 둘의 기간과 대상을 고치면 그 둘만 새 그룹으로 옮겨지고 앞 그룹은 그대로다`() {
        fx.holdDays(10)
        val admin = api.admin()
        val agency = homeAgency()
        val ids = fx.book(agency.id, fx.partner(agency.id).id, fx.stop(), fx.stop(), fx.stop())
        val (first, second, third) = ids
        val oldTarget = fx.target()
        val newTarget = fx.target()
        val previous = fx.approveDirectly(*ids.toTypedArray(), targetId = oldTarget.id)
        val previousRow = fx.groupRow(previous)
        val before = ids.map(fx::snapshot)
        val start = fx.periodStart().plusDays(10)
        val end = fx.periodEnd().plusDays(10)

        val group = fx.approvedGroup(fx.updateApproval(admin.headers, listOf(first, second), start, end, newTarget.id))

        assertThat(group).isNotEqualTo(previous)
        assertThat(fx.groupRow(previous)).isEqualTo(previousRow)
        assertThat(
            fx.groupRow(group).let {
                listOf(it.agencyId, it.contractTargetId, it.contractStartDate, it.contractEndDate, it.previousGroupId)
            },
        )
            .containsExactly(agency.id, newTarget.id, start, end, previous)
        assertThat(ids.map(fx::snapshot)).containsExactly(
            before[0].copy(approvalGroupId = group, historyCount = before[0].historyCount + 1),
            before[1].copy(approvalGroupId = group, historyCount = before[1].historyCount + 1),
            before[2],
        )
        assertThat(listOf(first, second).map { fx.actionsOf(it).last() }).containsOnly(BookingAction.APPROVAL_UPDATED)
        assertThat(fx.actionsOf(third).last()).isEqualTo(BookingAction.APPROVED)
        val audit = fx.audits(admin.member.id).single()
        assertThat(listOf(audit.action, audit.targetType, audit.targetId))
            .containsExactly(AuditAction.PARTNER_BOOKING_APPROVAL_UPDATE, AuditTargetType.BOOKING_APPROVAL_GROUP, group.toString())
        assertThat(audit.detail).contains(previous.toString(), group.toString(), oldTarget.id.toString(), newTarget.id.toString())
        assertThat(audit.detail).doesNotContain(oldTarget.name, newTarget.name, newTarget.businessNo)
    }

    @Test
    fun `고칠 기간에 계약이 겹치거나 가부킹 신청이 섞이면 아무것도 바꾸지 않고 걸린 건을 돌려준다`() {
        val admin = api.admin()
        val agency = homeAgency()
        val overlapping = fx.stop()
        val (first, second, pending) = fx.book(agency.id, fx.partner(agency.id).id, fx.stop(), overlapping, fx.stop())
        fx.approveDirectly(first, second)
        val start = fx.periodEnd().plusDays(10)
        val end = start.plusDays(30)
        fx.contract(overlapping, fx.startOf(start).plusDays(5), fx.startOf(end).plusDays(5))
        val before = listOf(first, second, pending).map(fx::snapshot)

        val overlapped = fx.reply(fx.updateApproval(admin.headers, listOf(first, second), start, end))
        val mixed = fx.reply(fx.updateApproval(admin.headers, listOf(first, pending), start, end))

        assertThat(overlapped.approved to overlapped.approvalGroupId).isEqualTo(false to null)
        assertThat(overlapped.failures.map { it.bookingId to it.errorCode }).containsExactly(second.toString() to "R0008")
        assertThat(overlapped.failures.single().conflicts).hasSize(1)
        assertThat(mixed.failures.map { it.bookingId to it.errorCode }).containsExactly(pending.toString() to "R0006")
        assertThat(listOf(first, second, pending).map(fx::snapshot)).isEqualTo(before)
        assertThat(fx.groupCount(agency.id)).isEqualTo(1L)
        assertThat(fx.audits(admin.member.id)).isEmpty()
    }

    @Test
    fun `거래 중지된 회사의 부킹과 사용 중지된 대상도 대상을 바꾸지 않으면 지난 날짜로도 고치고 대상을 바꿀 때만 대상을 확인한다`() {
        val admin = api.admin()
        val agency = homeAgency()
        val another = fx.agency()
        val (first, second) = fx.book(agency.id, fx.partner(agency.id).id, fx.stop(), fx.stop())
        val foreign = fx.book(another.id, fx.partner(another.id).id, fx.stop()).single()
        val target = fx.target()
        fx.approveDirectly(first, second, targetId = target.id)
        fx.approveDirectly(foreign)
        fx.changeTarget(target.id, ContractTargetStatus.INACTIVE)
        api.changeAgency(agency.id, SalesAgencyStatus.INACTIVE)
        val today = fx.today()
        val inactive = fx.target(ContractTargetStatus.INACTIVE)

        val group = fx.approvedGroup(fx.updateApproval(admin.headers, listOf(first), today.minusDays(1), today.plusDays(10), target.id))
        val before = listOf(second, foreign).map(fx::snapshot)
        val rejected = listOf(
            fx.updateApproval(admin.headers, listOf(second), today, today.minusDays(1), target.id),
            fx.updateApproval(admin.headers, listOf(second), today, today, UUID.randomUUID()),
            fx.updateApproval(admin.headers, listOf(second), today, today, inactive.id),
            fx.updateApproval(admin.headers, listOf(second, foreign), today, today, fx.defaultTarget.id),
        ).map { it.statusCode() to api.code(it) }

        assertThat(fx.groupRow(group).contractStartDate to fx.groupRow(group).contractTargetId).isEqualTo(today.minusDays(1) to target.id)
        assertThat(rejected).containsExactly(400 to "00260", 404 to "R0018", 409 to "R0019", 400 to "R0021")
        assertThat(listOf(second, foreign).map(fx::snapshot)).isEqualTo(before)
    }

    /** 정류장 기본 지역이 판매 구역인 회사 */
    private fun homeAgency(): TestAgency = fx.agency().also { fx.zone("PARTNER", it.id, HOME_REGION) }

    companion object {

        private const val RIVAL_REGION = "41110"
    }
}
