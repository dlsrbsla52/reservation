package com.media.bus.app.security

import com.media.bus.app.support.KST
import com.media.bus.app.support.PartnerApiFixture
import com.media.bus.app.support.PartnerApiTestConfig
import com.media.bus.app.support.PartnerBookingAdminFixture
import com.media.bus.app.support.PartnerBookingAdminFixture.Companion.EMPTY_REGION
import com.media.bus.app.support.PartnerBookingAdminFixture.Companion.HOME_REGION
import com.media.bus.app.support.PartnerBookingAdminFixture.Companion.RIVAL_REGION
import com.media.bus.app.support.PartnerBookingAdminFixture.Companion.STOP_PRICE
import com.media.bus.app.support.TestNotes
import com.media.bus.app.web.BusAppContextTest
import com.media.bus.contract.entity.member.MemberType
import com.media.bus.contract.entity.member.Permission
import com.media.bus.contract.security.LoginSite
import com.media.bus.iam.port.StopAdminPort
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
        val requester = fx.partner(agency.id, "신청직원")
        val stop = fx.stop(grade = "SA")
        val startDate = fx.today().plusDays(30)
        val contact = fx.contact()
        val bookingId = fx.book(
            agency.id,
            requester.id,
            stop,
            startDate = startDate,
            advertiserName = "테스트광고주",
            memo = "테스트메모",
            contact = contact,
        ).single()
        val stopInfo = stopAdminPort.getStopsByPks(listOf(stop.id)).single()

        val page = api.data(fx.list(master.headers, "?agencyId=${agency.id}"))
        val detail = api.data(fx.detail(master.headers, bookingId))

        assertThat(page.propertyNames()).containsExactlyInAnyOrder("items", "totalCnt", "pageRows", "pageNum")
        val item = page.path("items").single()
        assertThat(item.propertyNames()).containsExactlyInAnyOrder(*BOOKING_FIELDS, *REQUEST_FIELDS, "memo", "holdExpiresAt")
        assertThat(texts(item, "bookingId", "bookingGroupId", "agencyId", "agencyName", "requesterId", "requesterName")).containsExactly(
            bookingId.toString(),
            fx.groupOf(bookingId).toString(),
            agency.id.toString(),
            agency.name,
            requester.id.toString(),
            "신청직원",
        )
        assertThat(texts(item, "stopId", "standardStopId", "arsNo", "stopName", "xCrd", "yCrd", "salesGrade", "regionName")).containsExactly(
            stop.id.toString(),
            stop.stop.stopId,
            stop.stop.arsNo,
            stop.stop.name,
            stopInfo.xCrd,
            stopInfo.yCrd,
            "SA",
            fx.regionNameOf(stop),
        )
        assertThat(
            texts(item, "status", "desiredStartDate", "contractMonths", "advertiserName", "contactName", "contactPhone", "contactEmail", "memo"),
        )
            .containsExactly(
                "PENDING",
                startDate.toString(),
                PartnerBookingAdminFixture.CONTRACT_MONTHS.toString(),
                "테스트광고주",
                contact.name,
                contact.phone,
                contact.email,
                "테스트메모",
            )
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
    fun `가부킹 완료된 부킹은 사유가 나오고 확정 정보가 없으며 반려된 부킹은 사유가 나오고 만료 일시가 빠진다`() {
        fx.holdDays(7)
        val agency = fx.agency()
        val (approved, rejected) = fx.book(agency.id, fx.partner(agency.id).id, fx.stop(), fx.stop())

        val codes = listOf(
            fx.approve(master.headers, listOf(approved), "구역 확인함"),
            fx.reject(master.headers, listOf(rejected), "등급 다시 확인"),
        ).flatMap(fx::codes)

        assertThat(codes).containsExactly(approved.toString() to null, rejected.toString() to null)
        val items = fx.items(fx.list(master.headers, "?agencyId=${agency.id}")).associateBy { it.path("bookingId").asString() }
        val approvedItem = items.getValue(approved.toString())
        val rejectedItem = items.getValue(rejected.toString())
        assertThat(approvedItem.propertyNames()).containsExactlyInAnyOrder(*BOOKING_FIELDS, *REQUEST_FIELDS, "holdExpiresAt", "decisionReason")
        assertThat(texts(approvedItem, "status", "decisionReason")).containsExactly("APPROVED", "구역 확인함")
        assertThat(api.data(fx.detail(master.headers, approved)).path("booking")).isEqualTo(approvedItem)
        assertThat(rejectedItem.propertyNames()).containsExactlyInAnyOrder(*BOOKING_FIELDS, *REQUEST_FIELDS, "decisionReason")
        assertThat(texts(rejectedItem, "status", "decisionReason")).containsExactly("REJECTED", "등급 다시 확인")
    }

    @Test
    fun `확정된 부킹은 확정 정보가 칸 이름과 값 그대로 나오고 만료 일시가 없으며 계약 대상의 번호와 주소와 메모는 나오지 않는다`() {
        fx.holdDays(7)
        val agency = fx.agency()
        val stop = fx.stop()
        val id = fx.book(agency.id, fx.partner(agency.id).id, stop).single()
        fx.approveDirectly(id)
        val target = fx.target()
        val notes = TestNotes("시안 받음", "보고 예정", "교체 없음", "비고 메모")
        val bookingDate = fx.today().minusDays(2)
        val body = fx.confirmBody(
            listOf(id),
            fx.periodStart(),
            fx.periodEnd(),
            target.id,
            bookingDate,
            "LUMP_SUM",
            listOf(fx.item(id, notes = notes)),
        )

        val group = fx.confirmedGroup(fx.process(master.headers, "confirm", body))

        val item = fx.items(fx.list(master.headers, "?agencyId=${agency.id}")).single()
        assertThat(item.propertyNames()).containsExactlyInAnyOrder(*BOOKING_FIELDS, *REQUEST_FIELDS, "confirmation")
        assertThat(fx.textOrNull(item, "status")).isEqualTo("CONFIRMED")
        val confirmation = item.path("confirmation")
        assertThat(confirmation.propertyNames()).containsExactlyInAnyOrder(*CONFIRMATION_FIELDS)
        assertThat(texts(confirmation, *CONFIRMATION_FIELDS.filter { it != "unitPrice" }.toTypedArray())).containsExactly(
            group.toString(),
            target.id.toString(),
            target.name,
            bookingDate.toString(),
            fx.periodStart().toString(),
            fx.periodEnd().toString(),
            "LUMP_SUM",
            "SA",
            "STOP",
            fx.regionNameOf(stop),
            notes.creativeNote,
            notes.reportNote,
            notes.replacementNote,
            notes.note,
        )
        assertThat(fx.wonOrNull(confirmation, "unitPrice")).isEqualTo(STOP_PRICE)
        assertThat(item.toString()).doesNotContain(target.businessNo, target.address, target.memo)
        assertThat(api.data(fx.detail(master.headers, id)).path("booking")).isEqualTo(item)
    }

    @Test
    fun `목록에는 구역 판정이 없고 정류장의 지금 지역 이름이 나오며 등급이 없어진 정류장은 등급 칸이 빠진다`() {
        val home = fx.agency()
        val rival = fx.agency()
        fx.zone("PARTNER", home.id, HOME_REGION)
        fx.zone("PARTNER", rival.id, RIVAL_REGION)
        val stops = listOf(fx.stop(HOME_REGION), fx.stop(RIVAL_REGION), fx.stop(EMPTY_REGION), fx.stop(region = null), fx.stop(HOME_REGION))
        val homeIds = fx.book(home.id, fx.partner(home.id).id, *stops.toTypedArray())
        fx.removeGrade(stops.last())

        val homeItems = fx.items(fx.list(master.headers, "?agencyId=${home.id}")).associateBy { it.path("bookingId").asString() }
        val ordered = homeIds.map { homeItems.getValue(it.toString()) }

        assertThat(ordered.map { it.has("zoneJudgement") }).containsOnly(false).hasSize(5)
        assertThat(ordered.map { fx.textOrNull(it, "regionName") }).containsExactlyElementsOf(stops.map(fx::regionNameOf))
        assertThat(stops.take(3).map(fx::regionNameOf)).doesNotContainNull()
        assertThat(ordered.map { fx.textOrNull(it, "salesGrade") }).containsExactly("SA", "SA", "SA", "SA", null)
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
    fun `목록은 확정 그룹으로 걸러지고 종료일 지남은 확정 종료일이 오늘보다 앞인 확정만 남기며 되돌린 부킹은 둘 다에서 빠진다`() {
        val agency = fx.agency()
        val ids = fx.book(agency.id, fx.partner(agency.id).id, fx.stop(), fx.stop(), fx.stop(), fx.stop(), fx.stop())
        val (first, second, ended, reverted, approvedOnly) = ids
        ids.forEachIndexed { index, id -> fx.setCreatedAt(id, OffsetDateTime.now(KST).minusHours(10L - index)) }
        fx.approveDirectly(*ids.toTypedArray())
        val today = fx.today()
        val current = fx.confirmDirectly(first, second, start = today.minusDays(10), end = today)
        val past = fx.confirmDirectly(ended)
        val revertedPast = fx.confirmDirectly(reverted)
        fx.setGroupPeriod(past, today.minusDays(10), today.minusDays(1))
        fx.setGroupPeriod(revertedPast, today.minusDays(10), today.minusDays(1))
        fx.bookings.revertConfirm(UUID.randomUUID(), reverted, "일정 다시 잡음")
        val mine = "?agencyId=${agency.id}"

        assertThat(listed("?confirmGroupId=$current")).containsExactlyElementsOf(strings(second, first))
        assertThat(listed("?confirmGroupId=$past")).containsExactlyElementsOf(strings(ended))
        assertThat(listed("?confirmGroupId=$revertedPast")).isEmpty()
        assertThat(listed("$mine&status=CONFIRMED")).containsExactlyElementsOf(strings(ended, second, first))
        assertThat(listed("$mine&endedOnly=true")).containsExactlyElementsOf(strings(ended))
        assertThat(listed("$mine&endedOnly=true&status=CONFIRMED")).containsExactlyElementsOf(strings(ended))
        assertThat(listed("$mine&endedOnly=true&status=APPROVED")).isEmpty()
        assertThat(listed("$mine&status=APPROVED")).containsExactlyElementsOf(strings(approvedOnly, reverted))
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
        val ids = fx.book(agency.id, fx.partner(agency.id).id, *Array(9) { fx.stop() })
        val (toApprove, toCheck, toConfirm, toUpdate, toNotes) = ids
        val (toRevert, toReject, toCancel, toHold) = ids.drop(5)
        fx.approveDirectly(toCheck, toConfirm, toUpdate, toNotes, toRevert, toCancel, toHold)
        fx.confirmDirectly(toUpdate, toNotes, toRevert)

        api.assertSuccess(fx.list(admin.headers, "?agencyId=${agency.id}"))
        api.assertSuccess(fx.detail(admin.headers, toApprove))
        val replies = listOf(
            fx.checkConfirm(admin.headers, listOf(toCheck)),
            fx.confirm(admin.headers, listOf(toConfirm)),
            fx.updateConfirm(admin.headers, listOf(toUpdate), fx.periodStart().plusDays(1), fx.periodEnd().plusDays(1)),
        ).map(fx::reply)
        api.assertSuccess(fx.updateNotes(admin.headers, toNotes, TestNotes(note = "비고")))
        val codes = listOf(
            fx.approve(admin.headers, listOf(toApprove)),
            fx.revert(admin.headers, listOf(toRevert), "되돌린 사유"),
            fx.reject(admin.headers, listOf(toReject), "반려 사유"),
            fx.cancelApproval(admin.headers, listOf(toCancel), "가부킹 취소 사유"),
            fx.hold(admin.headers, listOf(toHold), OffsetDateTime.now(KST).plusDays(20)),
        ).flatMap(fx::codes)
        api.assertSuccess(fx.setting(admin.headers))
        api.assertSuccess(fx.putSetting(admin.headers, 14))

        assertThat(replies.map { it.confirmed to it.failures }).containsOnly(true to emptyList())
        assertThat(codes.map { it.second }).containsOnlyNulls().hasSize(5)
        assertThat(ids.map(fx::statusOf)).containsExactly(
            ReservationStatus.APPROVED,
            ReservationStatus.APPROVED,
            ReservationStatus.CONFIRMED,
            ReservationStatus.CONFIRMED,
            ReservationStatus.CONFIRMED,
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
        val (pending, approved, confirmed) = fx.book(agency.id, fx.partner(agency.id).id, fx.stop(), fx.stop(), fx.stop())
        fx.approveDirectly(approved, confirmed)
        val group = fx.confirmDirectly(confirmed)
        val before = listOf(pending, approved, confirmed).map(fx::snapshot)
        val items = fx.itemRows(group)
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
                fx.approve(login.headers, listOf(pending)),
                fx.checkConfirm(login.headers, listOf(approved)),
                fx.confirm(login.headers, listOf(approved)),
                fx.updateConfirm(login.headers, listOf(confirmed), fx.periodStart().plusDays(1), fx.periodEnd().plusDays(1)),
                fx.updateNotes(login.headers, confirmed, TestNotes(note = "비고")),
                fx.revert(login.headers, listOf(confirmed), "되돌린 사유"),
                fx.reject(login.headers, listOf(pending), "반려 사유"),
                fx.cancelApproval(login.headers, listOf(approved), "가부킹 취소 사유"),
                fx.hold(login.headers, listOf(approved), OffsetDateTime.now(KST).plusDays(20)),
                fx.setting(login.headers),
                fx.putSetting(login.headers, 30),
            ).map { it.statusCode() }

            assertThat(statuses).describedAs(login.member.loginId).containsOnly(403).hasSize(13)
        }
        assertThat(listOf(pending, approved, confirmed).map(fx::snapshot)).isEqualTo(before)
        assertThat(fx.itemRows(group)).isEqualTo(items)
        assertThat(fx.groupCount(agency.id) to fx.settingRowCount()).isEqualTo(1L to 0L)
    }

    @ParameterizedTest
    @ValueSource(strings = ["approve/check", "approval/update"])
    fun `없어진 승인 미리 확인과 승인 정보 수정 경로는 404다`(action: String) {
        val agency = fx.agency()
        val id = fx.book(agency.id, fx.partner(agency.id).id, fx.stop()).single()
        val before = fx.snapshot(id)

        val response = fx.process(
            master.headers,
            action,
            fx.confirmBody(listOf(id), fx.periodStart(), fx.periodEnd(), fx.defaultTarget.id, null, null),
        )

        assertThat(response.statusCode()).isEqualTo(404)
        assertThat(fx.snapshot(id)).isEqualTo(before)
    }

    @Test
    fun `반려와 가부킹 취소와 되돌리기는 사유가 없거나 비었으면 400이고 아무것도 바뀌지 않는다`() {
        val agency = fx.agency()
        val (pending, approved, confirmed) = fx.book(agency.id, fx.partner(agency.id).id, fx.stop(), fx.stop(), fx.stop())
        fx.approveDirectly(approved, confirmed)
        fx.confirmDirectly(confirmed)
        val before = listOf(pending, approved, confirmed).map(fx::snapshot)

        val statuses = withoutReason(pending).map { fx.process(master.headers, "reject", it).statusCode() } +
            withoutReason(approved).map { fx.process(master.headers, "cancel-approval", it).statusCode() } +
            withoutReason(confirmed).map { fx.process(master.headers, "confirm/revert", it).statusCode() }

        assertThat(statuses).containsOnly(400).hasSize(9)
        assertThat(listOf(pending, approved, confirmed).map(fx::snapshot)).isEqualTo(before)
    }

    @Test
    fun `승인은 사유 없이도 되고 이력에 사유가 없다`() {
        val agency = fx.agency()
        val pending = fx.book(agency.id, fx.partner(agency.id).id, fx.stop()).single()

        val codes = fx.codes(fx.process(master.headers, "approve", fx.body(listOf(pending))))

        assertThat(codes).containsExactly(pending.toString() to null)
        assertThat(fx.snapshot(pending).status to fx.snapshot(pending).confirmGroupId).isEqualTo(ReservationStatus.APPROVED to null)
        val last = api.data(fx.detail(master.headers, pending)).path("history").last()
        assertThat(fx.textOrNull(last, "action") to last.has("reason")).isEqualTo("APPROVED" to false)
    }

    @Test
    fun `승인과 반려와 가부킹 취소와 되돌리기의 사유를 신청한 회사가 부킹 상세에서 보고 확정 정보는 확정일 때만 있다`() {
        val agency = fx.agency()
        val ids = fx.book(agency.id, fx.partner(agency.id).id, fx.stop(), fx.stop(), fx.stop(), fx.stop(), fx.stop())
        val (approved, rejected, cancelled, reverted, confirmed) = ids
        fx.approveDirectly(cancelled, reverted, confirmed)
        val target = fx.target()
        val group = fx.confirmDirectly(reverted, confirmed, targetId = target.id)

        val codes = listOf(
            fx.approve(master.headers, listOf(approved), "구역 확인함"),
            fx.reject(master.headers, listOf(rejected), "등급 다시 확인"),
            fx.cancelApproval(master.headers, listOf(cancelled), "광고주 요청"),
            fx.revert(master.headers, listOf(reverted), "일정 다시 잡음"),
        ).flatMap(fx::codes)

        assertThat(codes.map { it.second }).containsOnlyNulls().hasSize(4)
        val seen = ids.map { id ->
            val detail = fx.bookings.findDetail(agency.id, id)
            Triple(detail.booking.decisionReason, detail.history.last().action, detail.history.last().reason)
        }
        assertThat(seen).containsExactly(
            Triple("구역 확인함", BookingAction.APPROVED, "구역 확인함"),
            Triple("등급 다시 확인", BookingAction.REJECTED, "등급 다시 확인"),
            Triple("광고주 요청", BookingAction.APPROVAL_CANCELLED, "광고주 요청"),
            Triple("일정 다시 잡음", BookingAction.CONFIRM_REVERTED, "일정 다시 잡음"),
            Triple(null, BookingAction.CONFIRMED, null),
        )
        val confirmations = ids.map { fx.bookings.findDetail(agency.id, it).booking.confirmation }
        assertThat(confirmations.take(4)).containsOnlyNulls()
        assertThat(confirmations.last()?.let { listOf(it.groupId, it.contractTargetName, it.contractStartDate, it.contractEndDate) })
            .containsExactly(group, target.name, fx.periodStart(), fx.periodEnd())
    }

    @Test
    fun `상세 이력에 처리한 쪽과 사람의 이름과 시각이 오래된 것부터 나오고 글자 칸 수정은 이력을 남기지 않는다`() {
        val agency = fx.agency()
        val requester = fx.partner(agency.id, "신청직원")
        val colleague = fx.partner(agency.id, "취소직원")
        val approver = fx.admin("승인관리자")
        val holder = fx.admin("기한관리자", MemberType.ADMIN_DEVELOPER)
        val confirmer = fx.admin("확정관리자")
        val updater = fx.admin("수정관리자")
        val (decided, withdrawn) = fx.book(agency.id, requester.id, fx.stop(), fx.stop())
        val until = OffsetDateTime.now(KST).plusDays(20).truncatedTo(ChronoUnit.SECONDS)

        val codes = fx.codes(fx.approve(approver.headers, listOf(decided), "구역 확인함")) +
            fx.codes(fx.hold(holder.headers, listOf(decided), until))
        fx.confirmedGroup(fx.confirm(confirmer.headers, listOf(decided)))
        fx.confirmedGroup(fx.updateConfirm(updater.headers, listOf(decided), fx.periodStart().plusDays(1), fx.periodEnd().plusDays(1)))
        api.assertSuccess(fx.updateNotes(updater.headers, decided, TestNotes(note = "비고")))
        val later = fx.codes(fx.revert(approver.headers, listOf(decided), "일정 다시 잡음")) +
            fx.codes(fx.cancelApproval(approver.headers, listOf(decided), "광고주 요청"))
        fx.bookings.cancel(agency.id, colleague.id, withdrawn)

        assertThat((codes + later).map { it.second }).containsOnlyNulls().hasSize(4)
        val history = api.data(fx.detail(master.headers, decided)).path("history").toList()
        assertThat(history.map { historyRow(it) }).containsExactly(
            listOf("REQUESTED", null, "PENDING", "PARTNER", requester.id.toString(), "신청직원", null),
            listOf("APPROVED", "PENDING", "APPROVED", "ADMIN", approver.member.id.toString(), "승인관리자", "구역 확인함"),
            listOf("HOLD_CHANGED", "APPROVED", "APPROVED", "ADMIN", holder.member.id.toString(), "기한관리자", null),
            listOf("CONFIRMED", "APPROVED", "CONFIRMED", "ADMIN", confirmer.member.id.toString(), "확정관리자", null),
            listOf("CONFIRM_UPDATED", "CONFIRMED", "CONFIRMED", "ADMIN", updater.member.id.toString(), "수정관리자", null),
            listOf("CONFIRM_REVERTED", "CONFIRMED", "APPROVED", "ADMIN", approver.member.id.toString(), "승인관리자", "일정 다시 잡음"),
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
    @ValueSource(strings = ["approve", "reject", "cancel-approval", "hold", "confirm/revert"])
    fun `건별 동작은 부킹 ID가 비었거나 100건을 넘으면 400이고 100건까지는 건별 결과를 요청 순서로 돌려준다`(action: String) {
        val ids = List(101) { UUID.randomUUID() }
        val body = { bookingIds: List<UUID> ->
            when (action) {
                "hold" -> fx.holdBody(bookingIds, false, OffsetDateTime.now(KST).plusDays(20))
                "approve" -> fx.body(bookingIds)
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
    @ValueSource(strings = ["confirm", "confirm/check", "confirm/update"])
    fun `확정 동작은 부킹 ID가 비었거나 100건을 넘으면 400이고 100건까지는 없는 부킹을 모두 요청 순서로 돌려준다`(action: String) {
        val ids = List(101) { UUID.randomUUID() }
        val body = { bookingIds: List<UUID> ->
            fx.confirmBody(bookingIds, fx.periodStart(), fx.periodEnd(), fx.defaultTarget.id, fx.today(), "MONTHLY")
        }

        val empty = fx.process(master.headers, action, body(emptyList()))
        val tooMany = fx.process(master.headers, action, body(ids))
        val limit = fx.reply(fx.process(master.headers, action, body(ids.take(100))))

        assertThat(listOf(empty, tooMany).map { it.statusCode() to api.code(it) }).containsOnly(400 to "00260").hasSize(2)
        assertThat(limit.confirmed to limit.confirmGroupId).isEqualTo(false to null)
        assertThat(limit.failures.map { it.bookingId to it.errorCode }).containsExactlyElementsOf(ids.take(100).map { it.toString() to "R0017" })
    }

    @ParameterizedTest
    @ValueSource(strings = ["confirm", "confirm/check", "confirm/update"])
    fun `확정과 미리 확인과 확정 정보 수정은 같은 부킹 ID가 두 번 있으면 400이고 아무것도 바뀌지 않는다`(action: String) {
        val agency = fx.agency()
        val (approved, confirmed) = fx.book(agency.id, fx.partner(agency.id).id, fx.stop(), fx.stop())
        fx.approveDirectly(approved, confirmed)
        fx.confirmDirectly(confirmed)
        val id = if (action == "confirm/update") confirmed else approved
        val before = fx.snapshot(id)

        val response = fx.process(
            master.headers,
            action,
            fx.confirmBody(listOf(id, id), fx.periodStart(), fx.periodEnd(), fx.defaultTarget.id, fx.today(), "MONTHLY"),
        )

        api.assertRejected(response, 400, "00260")
        assertThat(fx.snapshot(id)).isEqualTo(before)
        assertThat(fx.groupCount(agency.id)).isEqualTo(1L)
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
            "status",
            "desiredStartDate",
            "advertiserName",
            "createdAt",
        )

        private val REQUEST_FIELDS = arrayOf(
            "regionName",
            "contractMonths",
            "contactName",
            "contactPhone",
            "contactEmail",
        )

        private val CONFIRMATION_FIELDS = arrayOf(
            "groupId",
            "contractTargetId",
            "contractTargetName",
            "bookingDate",
            "contractStartDate",
            "contractEndDate",
            "paymentType",
            "grade",
            "unitPriceSource",
            "regionName",
            "creativeNote",
            "reportNote",
            "replacementNote",
            "note",
            "unitPrice",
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
