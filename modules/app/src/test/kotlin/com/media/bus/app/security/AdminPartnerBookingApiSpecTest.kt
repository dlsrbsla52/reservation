package com.media.bus.app.security

import com.media.bus.app.support.KST
import com.media.bus.app.support.PartnerApiFixture
import com.media.bus.app.support.PartnerApiTestConfig
import com.media.bus.app.support.PartnerBookingAdminFixture
import com.media.bus.app.support.PartnerBookingAdminFixture.Companion.HOME_REGION
import com.media.bus.app.web.BusAppContextTest
import com.media.bus.contract.entity.member.MemberType
import com.media.bus.contract.entity.member.Permission
import com.media.bus.contract.security.LoginSite
import com.media.bus.iam.port.StopAdminPort
import com.media.bus.reservation.booking.dto.BookingApprovalView
import com.media.bus.reservation.booking.entity.enums.BookingAction
import com.media.bus.reservation.reservation.entity.enums.ReservationStatus
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatCode
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.EnumSource
import org.junit.jupiter.params.provider.ValueSource
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.context.ApplicationContext
import org.springframework.context.annotation.Import
import tools.jackson.databind.JsonNode
import java.time.OffsetDateTime
import java.time.temporal.ChronoUnit
import java.util.*

/** 부킹 관리 API의 응답 칸, 목록 검색, 권한, 사유, 이력, 요청 크기를 실제 요청과 DB(H2)로 확인한다 */
@BusAppContextTest
@Import(PartnerApiTestConfig::class)
@DisplayName("부킹 관리 API")
class AdminPartnerBookingApiSpecTest {

    @Autowired
    private lateinit var api: PartnerApiFixture

    @Autowired
    private lateinit var context: ApplicationContext

    @Autowired
    private lateinit var stopAdminPort: StopAdminPort

    private val fx by lazy { PartnerBookingAdminFixture(api, context) }
    private val master by lazy { api.admin() }

    @BeforeEach
    fun setUp() = fx.prepare()

    @Test
    fun `목록과 상세의 부킹은 API 계약의 칸 이름과 값 그대로다`() {
        fx.holdDays(7)
        val agency = fx.agency()
        fx.zone("PARTNER", agency.id, HOME_REGION)
        val requester = fx.partner(agency.id, "신청직원")
        val stop = fx.stop(grade = "SA")
        val startDate = fx.today().plusDays(30)
        val bookingId = fx.book(agency.id, requester.id, stop, startDate = startDate, advertiserName = "테스트광고주", memo = "테스트메모").single()
        val stopInfo = stopAdminPort.getStopsByPks(listOf(stop.id)).single()

        val page = api.data(fx.list(master.headers, "?agencyId=${agency.id}"))
        val detail = api.data(fx.detail(master.headers, bookingId))

        assertThat(page.propertyNames()).containsExactlyInAnyOrder("items", "totalCnt", "pageRows", "pageNum")
        val item = page.path("items").single()
        assertThat(item.propertyNames()).containsExactlyInAnyOrder(*BOOKING_FIELDS, "advertiserName", "memo", "holdExpiresAt")
        assertThat(texts(item, "bookingId", "bookingGroupId", "agencyId", "agencyName", "requesterId", "requesterName")).containsExactly(
            bookingId.toString(),
            fx.groupOf(bookingId).toString(),
            agency.id.toString(),
            agency.name,
            requester.id.toString(),
            "신청직원",
        )
        assertThat(texts(item, "stopId", "standardStopId", "arsNo", "stopName", "xCrd", "yCrd", "salesGrade", "zoneJudgement")).containsExactly(
            stop.id.toString(),
            stop.stop.stopId,
            stop.stop.arsNo,
            stop.stop.name,
            stopInfo.xCrd,
            stopInfo.yCrd,
            "SA",
            "ALLOWED",
        )
        assertThat(texts(item, "status", "desiredStartDate", "advertiserName", "memo"))
            .containsExactly("PENDING", startDate.toString(), "테스트광고주", "테스트메모")
        assertOffsetDateTimes(item, "createdAt", "holdExpiresAt")
        assertThat(detail.propertyNames()).containsExactlyInAnyOrder("booking", "history")
        assertThat(detail.path("booking")).isEqualTo(item)
        val history = detail.path("history").single()
        assertThat(history.propertyNames()).isSubsetOf(*HISTORY_FIELDS).doesNotContain("fromStatus", "reason")
        assertThat(texts(history, "action", "toStatus", "actorType", "actorId", "actorName"))
            .containsExactly("REQUESTED", "PENDING", "PARTNER", requester.id.toString(), "신청직원")
        assertOffsetDateTimes(history, "createdAt")
    }

    @Test
    fun `가부킹 완료된 부킹은 사유와 승인 정보가 나오고 반려된 부킹은 사유가 나오며 만료 일시가 빠진다`() {
        fx.holdDays(7)
        val agency = fx.agency()
        fx.zone("PARTNER", agency.id, HOME_REGION)
        val (approved, rejected) = fx.book(agency.id, fx.partner(agency.id).id, fx.stop(), fx.stop())
        val target = fx.target()

        val group = fx.approvedGroup(fx.approve(master.headers, listOf(approved), "구역 확인함", targetId = target.id))
        assertThat(fx.codes(fx.reject(master.headers, listOf(rejected), "등급 다시 확인"))).containsExactly(rejected.toString() to null)

        val items = fx.items(fx.list(master.headers, "?agencyId=${agency.id}")).associateBy { it.path("bookingId").asString() }
        val approvedItem = items.getValue(approved.toString())
        val rejectedItem = items.getValue(rejected.toString())
        assertThat(approvedItem.propertyNames()).containsExactlyInAnyOrder(*BOOKING_FIELDS, "holdExpiresAt", "decisionReason", "approval")
        assertThat(texts(approvedItem, "status", "decisionReason")).containsExactly("APPROVED", "구역 확인함")
        val approval = approvedItem.path("approval")
        assertThat(approval.propertyNames()).containsExactlyInAnyOrder(*APPROVAL_FIELDS)
        assertThat(texts(approval, *APPROVAL_FIELDS)).containsExactly(
            group.toString(),
            fx.periodStart().toString(),
            fx.periodEnd().toString(),
            target.id.toString(),
            target.name,
        )
        assertThat(approvedItem.toString()).doesNotContain(target.businessNo, target.address, target.memo)
        assertThat(api.data(fx.detail(master.headers, approved)).path("booking")).isEqualTo(approvedItem)
        assertThat(rejectedItem.propertyNames()).containsExactlyInAnyOrder(*BOOKING_FIELDS, "decisionReason")
        assertThat(texts(rejectedItem, "status", "decisionReason")).containsExactly("REJECTED", "등급 다시 확인")
    }

    @Test
    fun `목록의 구역 판정은 부킹한 회사 기준이고 등급이 없어진 정류장은 등급 칸이 빠진다`() {
        val home = fx.agency()
        val rival = fx.agency()
        fx.zone("PARTNER", home.id, HOME_REGION)
        fx.zone("PARTNER", rival.id, RIVAL_REGION)
        val stops = listOf(fx.stop(HOME_REGION), fx.stop(RIVAL_REGION), fx.stop(EMPTY_REGION), fx.stop(region = null), fx.stop(HOME_REGION))
        val homeIds = fx.book(home.id, fx.partner(home.id).id, *stops.toTypedArray())
        val rivalId = fx.book(rival.id, fx.partner(rival.id).id, fx.stop(RIVAL_REGION)).single()
        fx.removeGrade(stops.last())

        val homeItems = fx.items(fx.list(master.headers, "?agencyId=${home.id}")).associateBy { it.path("bookingId").asString() }
        val rivalItem = fx.items(fx.list(master.headers, "?agencyId=${rival.id}")).single()

        assertThat(homeIds.map { homeItems.getValue(it.toString()).path("zoneJudgement").asString() })
            .containsExactly("ALLOWED", "OTHER_ZONE", "NO_ZONE", "UNKNOWN_REGION", "ALLOWED")
        assertThat(homeIds.map { fx.textOrNull(homeItems.getValue(it.toString()), "salesGrade") }).containsExactly("SA", "SA", "SA", "SA", null)
        assertThat(texts(rivalItem, "bookingId", "zoneJudgement")).containsExactly(rivalId.toString(), "ALLOWED")
    }

    @Test
    fun `목록은 신청한 때의 최신순이고 상태와 회사와 묶음 번호와 정류장과 신청일로 걸러진다`() {
        val agency = fx.agency()
        val another = fx.agency()
        val requester = fx.partner(agency.id).id
        val stops = List(3) { fx.stop() }
        val (oldest, middle) = fx.book(agency.id, requester, stops[0], stops[1])
        val newest = fx.book(agency.id, requester, stops[2]).single()
        val foreign = fx.book(another.id, fx.partner(another.id).id, fx.stop()).single()
        val today = fx.today()
        fx.setCreatedAt(oldest, today.minusDays(3).atTime(12, 0).atZone(KST).toOffsetDateTime())
        fx.setCreatedAt(middle, today.minusDays(2).atTime(23, 59, 59).atZone(KST).toOffsetDateTime())
        fx.setCreatedAt(newest, fx.startOf(today.minusDays(1)))
        fx.approveDirectly(middle)
        val mine = "?agencyId=${agency.id}"

        assertThat(listed(mine)).containsExactlyElementsOf(strings(newest, middle, oldest))
        assertThat(listed("$mine&status=APPROVED")).containsExactlyElementsOf(strings(middle))
        assertThat(listed("$mine&status=PENDING")).containsExactlyElementsOf(strings(newest, oldest))
        assertThat(listed("?agencyId=${another.id}")).containsExactlyElementsOf(strings(foreign))
        assertThat(listed("?bookingGroupId=${fx.groupOf(oldest)}")).containsExactlyElementsOf(strings(middle, oldest))
        assertThat(listed("$mine&keyword=${fx.encode(stops[2].stop.name)}")).containsExactlyElementsOf(strings(newest))
        assertThat(listed("$mine&keyword=${stops[0].stop.arsNo}")).containsExactlyElementsOf(strings(oldest))
        assertThat(listed("$mine&createdTo=${today.minusDays(2)}")).containsExactlyElementsOf(strings(middle, oldest))
        assertThat(listed("$mine&createdFrom=${today.minusDays(1)}")).containsExactlyElementsOf(strings(newest))
        assertThat(listed("$mine&createdFrom=${today.minusDays(2)}&createdTo=${today.minusDays(2)}")).containsExactlyElementsOf(strings(middle))
    }

    @Test
    fun `목록은 승인 그룹으로 걸러지고 종료일 지남은 승인 종료일이 오늘보다 앞인 가부킹 완료만 남긴다`() {
        val agency = fx.agency()
        val ids = fx.book(agency.id, fx.partner(agency.id).id, fx.stop(), fx.stop(), fx.stop(), fx.stop(), fx.stop())
        val (first, second, ended, cancelled) = ids
        ids.forEachIndexed { index, id -> fx.setCreatedAt(id, OffsetDateTime.now(KST).minusHours(10L - index)) }
        val today = fx.today()
        val current = fx.approveDirectly(first, second, start = today, end = today)
        val past = fx.approveDirectly(ended)
        val cancelledPast = fx.approveDirectly(cancelled)
        fx.setGroupPeriod(past, today.minusDays(10), today.minusDays(1))
        fx.setGroupPeriod(cancelledPast, today.minusDays(10), today.minusDays(1))
        fx.bookings.cancelApproval(UUID.randomUUID(), cancelled, "광고주 요청")
        val mine = "?agencyId=${agency.id}"

        assertThat(listed("?approvalGroupId=$current")).containsExactlyElementsOf(strings(second, first))
        assertThat(listed("?approvalGroupId=$past")).containsExactlyElementsOf(strings(ended))
        assertThat(listed("$mine&endedOnly=true")).containsExactlyElementsOf(strings(ended))
        assertThat(listed("$mine&endedOnly=true&status=APPROVED")).containsExactlyElementsOf(strings(ended))
        assertThat(listed("$mine&endedOnly=true&status=PENDING")).isEmpty()
    }

    @Test
    fun `목록은 쪽 번호와 크기로 나뉘고 모르는 상태 이름은 400이다`() {
        val agency = fx.agency()
        val ids = fx.book(agency.id, fx.partner(agency.id).id, fx.stop(), fx.stop(), fx.stop())
        ids.forEachIndexed { index, id -> fx.setCreatedAt(id, OffsetDateTime.now(KST).minusHours(10L - index)) }

        val page = api.data(fx.list(master.headers, "?agencyId=${agency.id}&page=1&size=2"))

        assertThat(page.path("items").toList().map { it.path("bookingId").asString() }).containsExactly(ids[0].toString())
        assertThat(
            listOf(page.path("totalCnt").asLong(), page.path("pageRows").asLong(), page.path("pageNum").asLong()),
        ).containsExactly(3L, 2L, 1L)
        assertThat(fx.list(master.headers, "?agencyId=${agency.id}&status=UNKNOWN").statusCode()).isEqualTo(400)
    }

    @Test
    fun `없는 부킹의 상세는 404 R0017이다`() {
        api.assertRejected(fx.detail(master.headers, UUID.randomUUID()), 404, "R0017")
    }

    @ParameterizedTest
    @EnumSource(MemberType::class, names = ["ADMIN_MASTER", "ADMIN_DEVELOPER"])
    fun `최고 관리자와 개발 관리자는 조회하고 모든 동작과 설정을 처리한다`(type: MemberType) {
        val admin = api.admin(type)
        val agency = fx.agency()
        fx.zone("PARTNER", agency.id, HOME_REGION)
        val ids = fx.book(agency.id, fx.partner(agency.id).id, fx.stop(), fx.stop(), fx.stop(), fx.stop(), fx.stop(), fx.stop())
        val (toCheck, toApprove, toUpdate, toReject, toCancel) = ids
        val toHold = ids[5]
        fx.approveDirectly(toUpdate, toCancel, toHold)

        api.assertSuccess(fx.list(admin.headers, "?agencyId=${agency.id}"))
        api.assertSuccess(fx.detail(admin.headers, toApprove))
        val replies = listOf(
            fx.check(admin.headers, listOf(toCheck)),
            fx.approve(admin.headers, listOf(toApprove)),
            fx.updateApproval(admin.headers, listOf(toUpdate), fx.periodStart().plusDays(1), fx.periodEnd().plusDays(1)),
        ).map(fx::reply)
        val codes = listOf(
            fx.reject(admin.headers, listOf(toReject), "반려 사유"),
            fx.cancelApproval(admin.headers, listOf(toCancel), "가부킹 취소 사유"),
            fx.hold(admin.headers, listOf(toHold), OffsetDateTime.now(KST).plusDays(20)),
        ).flatMap(fx::codes)
        api.assertSuccess(fx.setting(admin.headers))
        api.assertSuccess(fx.putSetting(admin.headers, 14))

        assertThat(replies.map { it.approved to it.failures }).containsOnly(true to emptyList())
        assertThat(codes).containsExactly(toReject.toString() to null, toCancel.toString() to null, toHold.toString() to null)
        assertThat(listOf(toCheck, toApprove, toUpdate, toReject, toCancel, toHold).map(fx::statusOf)).containsExactly(
            ReservationStatus.PENDING,
            ReservationStatus.APPROVED,
            ReservationStatus.APPROVED,
            ReservationStatus.REJECTED,
            ReservationStatus.REJECTED,
            ReservationStatus.APPROVED,
        )
        assertThat(fx.holdDaysInDb()).isEqualTo(14)
    }

    @Test
    fun `일반 관리자와 파트너와 관리 권한이 없는 최고 관리자는 모든 부킹 관리 API가 403이고 아무것도 바뀌지 않는다`() {
        val agency = fx.agency()
        fx.zone("PARTNER", agency.id, HOME_REGION)
        val (pending, approved) = fx.book(agency.id, fx.partner(agency.id).id, fx.stop(), fx.stop())
        fx.approveDirectly(approved)
        val before = listOf(pending, approved).map(fx::snapshot)
        val logins = listOf(
            api.loggedIn(api.saveMember(MemberType.ADMIN_USER), MemberType.ADMIN_USER, LoginSite.ADMIN),
            api.loggedIn(
                api.saveMember(MemberType.ADMIN_MASTER),
                MemberType.ADMIN_MASTER,
                LoginSite.ADMIN,
                Permission.entries.toSet() - Permission.MANAGE,
            ),
            api.readyPartner(),
        )

        logins.forEach { login ->
            val statuses = listOf(
                fx.list(login.headers),
                fx.detail(login.headers, pending),
                fx.check(login.headers, listOf(pending)),
                fx.approve(login.headers, listOf(pending)),
                fx.updateApproval(login.headers, listOf(approved), fx.periodStart().plusDays(1), fx.periodEnd().plusDays(1)),
                fx.reject(login.headers, listOf(pending), "반려 사유"),
                fx.cancelApproval(login.headers, listOf(approved), "가부킹 취소 사유"),
                fx.hold(login.headers, listOf(approved), OffsetDateTime.now(KST).plusDays(20)),
                fx.setting(login.headers),
                fx.putSetting(login.headers, 30),
            ).map { it.statusCode() }

            assertThat(statuses).describedAs(login.member.loginId).containsOnly(403).hasSize(10)
        }
        assertThat(listOf(pending, approved).map(fx::snapshot)).isEqualTo(before)
        assertThat(fx.groupCount(agency.id) to fx.settingRowCount()).isEqualTo(1L to 0L)
    }

    @Test
    fun `반려와 가부킹 취소는 사유가 없거나 비었으면 400이고 아무것도 바뀌지 않는다`() {
        val agency = fx.agency()
        val (pending, approved) = fx.book(agency.id, fx.partner(agency.id).id, fx.stop(), fx.stop())
        fx.approveDirectly(approved)
        val before = listOf(pending, approved).map(fx::snapshot)

        val statuses = withoutReason(pending).map { fx.process(master.headers, "reject", it).statusCode() } +
            withoutReason(approved).map { fx.process(master.headers, "cancel-approval", it).statusCode() }

        assertThat(statuses).containsExactly(400, 400, 400, 400, 400, 400)
        assertThat(listOf(pending, approved).map(fx::snapshot)).isEqualTo(before)
    }

    @Test
    fun `승인은 사유 없이도 되고 이력에 사유가 없다`() {
        val agency = fx.agency()
        fx.zone("PARTNER", agency.id, HOME_REGION)
        val pending = fx.book(agency.id, fx.partner(agency.id).id, fx.stop()).single()
        val body = fx.approvalBody(listOf(pending), fx.periodStart(), fx.periodEnd(), fx.defaultTarget.id)

        val group = fx.approvedGroup(fx.process(master.headers, "approve", body))

        assertThat(fx.snapshot(pending).status to fx.snapshot(pending).approvalGroupId).isEqualTo(ReservationStatus.APPROVED to group)
        val last = api.data(fx.detail(master.headers, pending)).path("history").last()
        assertThat(fx.textOrNull(last, "action") to last.has("reason")).isEqualTo("APPROVED" to false)
    }

    @Test
    fun `승인과 반려와 가부킹 취소의 사유와 가부킹 완료의 기간과 대상 이름을 신청한 회사가 부킹 상세에서 본다`() {
        val agency = fx.agency()
        fx.zone("PARTNER", agency.id, HOME_REGION)
        val (approved, rejected, cancelled) = fx.book(agency.id, fx.partner(agency.id).id, fx.stop(), fx.stop(), fx.stop())
        fx.approveDirectly(cancelled)
        val target = fx.target()

        val group = fx.approvedGroup(fx.approve(master.headers, listOf(approved), "구역 확인함", targetId = target.id))
        val codes = listOf(
            fx.reject(master.headers, listOf(rejected), "등급 다시 확인"),
            fx.cancelApproval(master.headers, listOf(cancelled), "광고주 요청"),
        ).flatMap(fx::codes)

        assertThat(codes.map { it.second }).containsExactly(null, null)
        val seen = listOf(approved, rejected, cancelled).map { id ->
            val detail = fx.bookings.findDetail(agency.id, id)
            Triple(detail.booking.decisionReason, detail.history.last().action, detail.history.last().reason)
        }
        assertThat(seen).containsExactly(
            Triple("구역 확인함", BookingAction.APPROVED, "구역 확인함"),
            Triple("등급 다시 확인", BookingAction.REJECTED, "등급 다시 확인"),
            Triple("광고주 요청", BookingAction.APPROVAL_CANCELLED, "광고주 요청"),
        )
        assertThat(listOf(approved, rejected, cancelled).map { fx.bookings.findDetail(agency.id, it).booking.approval }).containsExactly(
            BookingApprovalView(group, target.id, target.name, fx.periodStart(), fx.periodEnd()),
            null,
            null,
        )
    }

    @Test
    fun `상세 이력에 처리한 쪽과 사람의 이름과 시각이 오래된 것부터 나온다`() {
        val agency = fx.agency()
        fx.zone("PARTNER", agency.id, HOME_REGION)
        val requester = fx.partner(agency.id, "신청직원")
        val colleague = fx.partner(agency.id, "취소직원")
        val approver = fx.admin("승인관리자")
        val holder = fx.admin("기한관리자", MemberType.ADMIN_DEVELOPER)
        val updater = fx.admin("수정관리자")
        val (decided, withdrawn) = fx.book(agency.id, requester.id, fx.stop(), fx.stop())
        val until = OffsetDateTime.now(KST).plusDays(20).truncatedTo(ChronoUnit.SECONDS)

        fx.approvedGroup(fx.approve(approver.headers, listOf(decided), "구역 확인함"))
        val held = fx.codes(fx.hold(holder.headers, listOf(decided), until))
        fx.approvedGroup(fx.updateApproval(updater.headers, listOf(decided), fx.periodStart().plusDays(1), fx.periodEnd().plusDays(1)))
        val cancelled = fx.codes(fx.cancelApproval(approver.headers, listOf(decided), "광고주 요청"))
        fx.bookings.cancel(agency.id, colleague.id, withdrawn)

        assertThat((held + cancelled).map { it.second }).containsExactly(null, null)
        val history = api.data(fx.detail(master.headers, decided)).path("history").toList()
        assertThat(history.map { historyRow(it) }).containsExactly(
            listOf("REQUESTED", null, "PENDING", "PARTNER", requester.id.toString(), "신청직원", null),
            listOf("APPROVED", "PENDING", "APPROVED", "ADMIN", approver.member.id.toString(), "승인관리자", "구역 확인함"),
            listOf("HOLD_CHANGED", "APPROVED", "APPROVED", "ADMIN", holder.member.id.toString(), "기한관리자", null),
            listOf("APPROVAL_UPDATED", "APPROVED", "APPROVED", "ADMIN", updater.member.id.toString(), "수정관리자", null),
            listOf("APPROVAL_CANCELLED", "APPROVED", "REJECTED", "ADMIN", approver.member.id.toString(), "승인관리자", "광고주 요청"),
        )
        assertThat(
            history.map {
                OffsetDateTime.parse(it.path("createdAt").asString())
            },
        ).isSortedAccordingTo(compareBy<OffsetDateTime> { it.toInstant() })
        assertThat(historyRow(api.data(fx.detail(master.headers, withdrawn)).path("history").last()))
            .containsExactly("CANCELLED", "PENDING", "CANCELLED", "PARTNER", colleague.id.toString(), "취소직원", null)
    }

    @Test
    fun `자동 만료 이력은 SYSTEM이고 처리한 사람이 없다`() {
        val agency = fx.agency()
        val id = fx.book(agency.id, fx.partner(agency.id).id, fx.stop()).single()

        fx.expire(id)

        val last = api.data(fx.detail(master.headers, id)).path("history").last()
        assertThat(historyRow(last).take(4)).containsExactly("EXPIRED", "PENDING", "EXPIRED", "SYSTEM")
        assertThat(last.propertyNames()).doesNotContain("actorId", "actorName")
    }

    @ParameterizedTest
    @ValueSource(strings = ["reject", "cancel-approval", "hold"])
    fun `건별 동작은 부킹 ID가 비었거나 100건을 넘으면 400이고 100건까지는 건별 결과를 요청 순서로 돌려준다`(action: String) {
        val ids = List(101) { UUID.randomUUID() }
        val body = { bookingIds: List<UUID> ->
            when (action) {
                "hold" -> fx.holdBody(bookingIds, false, OffsetDateTime.now(KST).plusDays(20))
                else -> fx.body(bookingIds, "reason" to "처리 사유")
            }
        }

        val empty = fx.process(master.headers, action, body(emptyList()))
        val tooMany = fx.process(master.headers, action, body(ids))
        val limit = fx.process(master.headers, action, body(ids.take(100)))

        assertThat(listOf(empty, tooMany).map { it.statusCode() }).containsExactly(400, 400)
        val outcomes = fx.outcomes(limit)
        assertThat(outcomes.map { it.bookingId }).containsExactlyElementsOf(ids.take(100).map(UUID::toString))
        assertThat(outcomes.map { it.success }).containsOnly(false)
        assertThat(api.data(limit).path("successCount").asInt() to api.data(limit).path("failureCount").asInt()).isEqualTo(0 to 100)
    }

    @ParameterizedTest
    @ValueSource(strings = ["approve", "approve/check", "approval/update"])
    fun `승인 동작은 부킹 ID가 비었거나 100건을 넘으면 400이고 100건까지는 없는 부킹을 모두 요청 순서로 돌려준다`(action: String) {
        val ids = List(101) { UUID.randomUUID() }
        val body = { bookingIds: List<UUID> -> fx.approvalBody(bookingIds, fx.periodStart(), fx.periodEnd(), fx.defaultTarget.id) }

        val empty = fx.process(master.headers, action, body(emptyList()))
        val tooMany = fx.process(master.headers, action, body(ids))
        val limit = fx.reply(fx.process(master.headers, action, body(ids.take(100))))

        assertThat(listOf(empty, tooMany).map { it.statusCode() }).containsExactly(400, 400)
        assertThat(limit.approved to limit.approvalGroupId).isEqualTo(false to null)
        assertThat(limit.failures.map { it.bookingId to it.errorCode }).containsExactlyElementsOf(ids.take(100).map { it.toString() to "R0017" })
    }

    @ParameterizedTest
    @ValueSource(strings = ["approve", "approve/check"])
    fun `승인과 미리 확인은 같은 부킹 ID가 두 번 있으면 400이고 아무것도 바뀌지 않는다`(action: String) {
        val agency = fx.agency()
        fx.zone("PARTNER", agency.id, HOME_REGION)
        val pending = fx.book(agency.id, fx.partner(agency.id).id, fx.stop()).single()
        val before = fx.snapshot(pending)

        val response = fx.process(
            master.headers,
            action,
            fx.approvalBody(listOf(pending, pending), fx.periodStart(), fx.periodEnd(), fx.defaultTarget.id),
        )

        api.assertRejected(response, 400, "00260")
        assertThat(fx.snapshot(pending)).isEqualTo(before)
        assertThat(fx.groupCount(agency.id)).isZero()
    }

    private fun listed(query: String): List<String> = fx.ids(fx.list(master.headers, query))

    private fun strings(vararg ids: UUID): List<String> = ids.map(UUID::toString)

    private fun texts(node: JsonNode, vararg names: String): List<String?> = names.map { fx.textOrNull(node, it) }

    private fun historyRow(node: JsonNode): List<String?> =
        listOf("action", "fromStatus", "toStatus", "actorType", "actorId", "actorName", "reason").map { fx.textOrNull(node, it) }

    private fun withoutReason(bookingId: UUID): List<String> =
        listOf(fx.body(listOf(bookingId)), fx.body(listOf(bookingId), "reason" to ""), fx.body(listOf(bookingId), "reason" to "   "))

    private fun assertOffsetDateTimes(node: JsonNode, vararg names: String) = names.forEach { name ->
        assertThatCode { OffsetDateTime.parse(node.path(name).asString()) }.describedAs(name).doesNotThrowAnyException()
    }

    companion object {

        private const val RIVAL_REGION = "41110"
        private const val EMPTY_REGION = "11140"

        private val BOOKING_FIELDS = arrayOf(
            "bookingId",
            "bookingGroupId",
            "agencyId",
            "agencyName",
            "requesterId",
            "requesterName",
            "stopId",
            "standardStopId",
            "arsNo",
            "stopName",
            "xCrd",
            "yCrd",
            "salesGrade",
            "zoneJudgement",
            "status",
            "desiredStartDate",
            "createdAt",
        )

        private val APPROVAL_FIELDS = arrayOf(
            "groupId",
            "contractStartDate",
            "contractEndDate",
            "contractTargetId",
            "contractTargetName",
        )

        private val HISTORY_FIELDS = arrayOf(
            "action",
            "fromStatus",
            "toStatus",
            "reason",
            "holdExpiresAt",
            "actorType",
            "actorId",
            "actorName",
            "createdAt",
        )
    }
}
