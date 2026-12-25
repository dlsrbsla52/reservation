package com.media.bus.app.security

import com.media.bus.app.support.ConfirmConflictView
import com.media.bus.app.support.ConfirmItemView
import com.media.bus.app.support.GroupRow
import com.media.bus.app.support.ItemRow
import com.media.bus.app.support.KST
import com.media.bus.app.support.PartnerApiFixture
import com.media.bus.app.support.PartnerApiTestConfig
import com.media.bus.app.support.PartnerBookingAdminFixture
import com.media.bus.app.support.PartnerBookingAdminFixture.Companion.BOOKING_PATH
import com.media.bus.app.support.PartnerBookingAdminFixture.Companion.HOME_REGION
import com.media.bus.app.support.PartnerBookingAdminFixture.Companion.RIVAL_REGION
import com.media.bus.app.support.PartnerBookingAdminFixture.Companion.STOP_PRICE
import com.media.bus.app.support.TestNotes
import com.media.bus.app.web.BusAppContextTest
import com.media.bus.common.exceptions.BusinessException
import com.media.bus.iam.audit.AuditAction
import com.media.bus.iam.audit.AuditTargetType
import com.media.bus.iam.sales.entity.enums.SalesAgencyStatus
import com.media.bus.reservation.booking.entity.enums.BookingAction
import com.media.bus.reservation.booking.entity.enums.UnitPriceSource
import com.media.bus.reservation.contract.entity.enums.ContractStatus
import com.media.bus.reservation.contract.pricing.PaymentPlan
import com.media.bus.reservation.contracttarget.entity.enums.ContractTargetStatus
import com.media.bus.reservation.reservation.entity.enums.ReservationStatus
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.context.ApplicationContext
import org.springframework.context.annotation.Import
import java.math.BigDecimal
import java.net.http.HttpResponse
import java.time.LocalDate
import java.time.OffsetDateTime
import java.util.*

/** 확정 그룹과 줄, 확정 기간과 계약 겹침, 미리 확인, 요청 전체의 거절, items, 확정 정보 수정, 글자 칸 수정, 되돌리기를 실제 요청과 DB(H2)로 확인한다 */
@BusAppContextTest
@Import(PartnerApiTestConfig::class)
@DisplayName("부킹 관리 확정")
class AdminPartnerBookingConfirmSpecTest {

    @Autowired
    private lateinit var api: PartnerApiFixture

    @Autowired
    private lateinit var context: ApplicationContext

    private val fx by lazy { PartnerBookingAdminFixture(api, context) }
    private val master by lazy { api.admin() }

    @BeforeEach
    fun setUp() = fx.prepare()

    @Test
    fun `세 건을 확정하면 확정 그룹 하나와 부킹마다 줄 하나와 이력 하나가 생기고 만료가 없어지며 감사 로그는 요청마다 한 줄이다`() {
        fx.holdDays(10)
        val admin = api.admin()
        val agency = fx.agency()
        val target = fx.target()
        val contact = fx.contact()
        val advertiser = "advertiser-${UUID.randomUUID()}"
        val stops = List(3) { fx.stop() }
        val ids = fx.book(agency.id, fx.partner(agency.id).id, *stops.toTypedArray(), advertiserName = advertiser, contact = contact)
        fx.approveDirectly(*ids.toTypedArray())
        val approved = ids.map(fx::snapshot)
        val notes = markedNotes()
        val bookingDate = fx.today().minusDays(3)
        val start = fx.periodStart()
        val end = fx.periodEnd()
        val body = fx.confirmBody(ids, start, end, target.id, bookingDate, "LUMP_SUM", listOf(fx.item(ids[0], notes = notes)))

        val group = fx.confirmedGroup(fx.process(admin.headers, "confirm", body))

        assertThat(approved.map { it.holdExpiresAt }).allMatch { it != null }
        assertThat(ids.map(fx::snapshot)).containsExactlyElementsOf(
            approved.map {
                it.copy(
                    status = ReservationStatus.CONFIRMED,
                    holdExpiresAt = null,
                    confirmGroupId = group,
                    historyCount =
                    it.historyCount + 1,
                )
            },
        )
        assertThat(ids.map { fx.actionsOf(it).last() }).containsOnly(BookingAction.CONFIRMED)
        assertThat(
            fx.groupRow(group),
        ).isEqualTo(GroupRow(agency.id, target.id, bookingDate, start, end, PaymentPlan.LUMP_SUM, admin.member.id, null))
        assertThat(fx.groupCount(agency.id)).isEqualTo(1L)
        assertThat(fx.regionNameOf(stops[0])).isNotBlank()
        assertThat(fx.itemRows(group)).isEqualTo(
            ids.zip(stops).associate { (id, stop) ->
                id to ItemRow(
                    stop.stop.stopId,
                    stop.stop.arsNo,
                    stop.stop.name,
                    "SA",
                    STOP_PRICE,
                    UnitPriceSource.STOP,
                    fx.regionNameOf(stop),
                    if (id == ids[0]) notes else TestNotes(),
                )
            },
        )
        val listed = fx.items(api.send("GET", "$BOOKING_PATH?confirmGroupId=$group", admin.headers))
        assertThat(listed.map { it.path("bookingId").asString() }).containsExactlyInAnyOrderElementsOf(ids.map(UUID::toString))
        assertThat(listed.map { it.path("confirmation").path("groupId").asString() }).containsOnly(group.toString())
        val audit = fx.audits(admin.member.id).single()
        assertThat(listOf(audit.action, audit.targetType, audit.targetId))
            .containsExactly(AuditAction.PARTNER_BOOKING_CONFIRM, AuditTargetType.BOOKING_CONFIRM_GROUP, group.toString())
        assertThat(
            audit.detail,
        ).contains(*ids.map(UUID::toString).toTypedArray(), target.id.toString(), start.toString(), end.toString(), "LUMP_SUM")
        assertThat(audit.detail).doesNotContain(
            advertiser,
            contact.name,
            contact.phone,
            contact.email,
            target.name,
            target.businessNo,
            STOP_PRICE.toString(),
            *noteTexts(notes),
        )
    }

    @Test
    fun `확정은 하나라도 걸리면 아무것도 확정하지 않고 걸린 건을 모두 요청 순서로 돌려준다`() {
        fx.holdDays(10)
        val admin = api.admin()
        val agency = fx.agency()
        val (first, pending, confirmed, last) = fx.book(agency.id, fx.partner(agency.id).id, fx.stop(), fx.stop(), fx.stop(), fx.stop())
        fx.approveDirectly(first, confirmed, last)
        fx.confirmDirectly(confirmed)
        val unknown = UUID.randomUUID()
        val before = listOf(first, pending, confirmed, last).map(fx::snapshot)

        val reply = fx.reply(fx.confirm(admin.headers, listOf(first, pending, unknown, confirmed, last)))

        assertThat(reply.confirmed to reply.confirmGroupId).isEqualTo(false to null)
        assertThat(reply.failures.map { Triple(it.bookingId, it.errorCode, it.hasMessage) }).containsExactly(
            Triple(pending.toString(), "R0006", true),
            Triple(unknown.toString(), "R0017", true),
            Triple(confirmed.toString(), "R0006", true),
        )
        assertThat(listOf(first, pending, confirmed, last).map(fx::snapshot)).isEqualTo(before)
        assertThat(listOf(first, last).map(fx::itemCountOf)).containsOnly(0L)
        assertThat(fx.groupCount(agency.id)).isEqualTo(1L)
        assertThat(fx.audits(admin.member.id)).isEmpty()
        fx.confirmedGroup(fx.confirm(admin.headers, listOf(first, last)))
        assertThat(listOf(first, last).map(fx::statusOf)).containsOnly(ReservationStatus.CONFIRMED)
    }

    @Test
    fun `계약이 확정 시작일 0시에 끝나거나 종료일 다음 날 0시에 시작하면 확정되고 1초라도 겹치면 막는다`() {
        val agency = fx.agency()
        val stops = List(8) { fx.stop() }
        val ids = fx.book(agency.id, fx.partner(agency.id).id, *stops.toTypedArray())
        fx.approveDirectly(*ids.toTypedArray())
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

        val refused = fx.failureCodes(fx.confirm(master.headers, ids))
        val unchanged = ids.map(fx::snapshot)
        val allowed = listOf(ids[0], ids[2], ids[4], ids[5], ids[6])
        val group = fx.confirmedGroup(fx.confirm(master.headers, allowed))

        assertThat(refused).containsExactly(ids[1].toString() to "R0008", ids[3].toString() to "R0008", ids[7].toString() to "R0008")
        assertThat(unchanged).isEqualTo(before)
        assertThat(allowed.map { fx.snapshot(it).confirmGroupId }).containsOnly(group)
    }

    @Test
    fun `겹친 계약마다 계약자와 시작일과 종료 일시 1초 전의 날짜를 정류장 이름과 함께 돌려준다`() {
        val agency = fx.agency()
        val (twice, once, free) = List(3) { fx.stop() }
        val ids = fx.book(agency.id, fx.partner(agency.id).id, twice, once, free)
        fx.approveDirectly(*ids.toTypedArray())
        val startDate = fx.periodStart()
        val endDate = fx.periodEnd()
        val start = fx.startOf(startDate)
        val member = fx.namedMember("계약회원")
        val earlier = fx.contract(twice, start.minusDays(10), start.plusDays(5), memberId = member)
        val later = fx.contract(twice, start.plusDays(20), fx.startOf(endDate.plusDays(30)).plusHours(12), name = "테스트 계약 둘")
        val whole = fx.contract(once, start, fx.startOf(endDate.plusDays(1)), name = "테스트 계약 셋")

        val reply = fx.reply(fx.confirm(master.headers, ids))

        assertThat(reply.confirmed).isFalse()
        assertThat(reply.failures.map { Triple(it.bookingId, it.errorCode, it.stopName) }).containsExactly(
            Triple(ids[0].toString(), "R0008", twice.stop.name),
            Triple(ids[1].toString(), "R0008", once.stop.name),
        )
        assertThat(reply.failures.map { it.hasMessage }).containsOnly(true)
        assertThat(reply.failures[0].conflicts).containsExactlyInAnyOrder(
            ConfirmConflictView(earlier.toString(), "계약회원", startDate.minusDays(10).toString(), startDate.plusDays(4).toString()),
            ConfirmConflictView(later.toString(), "테스트 계약 둘", startDate.plusDays(20).toString(), endDate.plusDays(30).toString()),
        )
        assertThat(reply.failures[1].conflicts).containsExactly(
            ConfirmConflictView(whole.toString(), "테스트 계약 셋", startDate.toString(), endDate.toString()),
        )
    }

    @Test
    fun `미리 확인은 아무것도 저장하지 않고 확정과 같은 결과와 건마다 서버가 정한 값을 요청 순서로 준다`() {
        val admin = api.admin()
        val agency = fx.agency()
        fx.zone("PARTNER", agency.id, HOME_REGION)
        fx.zone("PARTNER", fx.agency().id, RIVAL_REGION)
        val stops = listOf(fx.stop(), fx.stop(RIVAL_REGION), fx.stop(), fx.stop(), fx.stop(region = null))
        val ids = fx.book(agency.id, fx.partner(agency.id).id, *stops.toTypedArray())
        val (ok, rival, overlapping, ungraded, unknownRegion) = ids
        fx.approveDirectly(*ids.toTypedArray())
        fx.contract(stops[2], fx.startOf(fx.periodStart()).plusDays(3), fx.startOf(fx.periodStart()).plusDays(40))
        fx.removeGrade(stops[3])
        val before = ids.map(fx::snapshot)

        val failingCheck = fx.checkConfirm(admin.headers, ids)
        val passingCheck = fx.reply(fx.checkConfirm(admin.headers, listOf(ok, rival, unknownRegion)))
        val savedNothing = ids.map(fx::snapshot)
        val failingConfirm = fx.confirm(admin.headers, ids)
        val checked = fx.reply(failingCheck)
        val refused = fx.reply(failingConfirm)

        assertThat(checked.confirmed to checked.confirmGroupId).isEqualTo(false to null)
        assertThat(checked.failures.map { it.bookingId to it.errorCode })
            .containsExactly(overlapping.toString() to "R0008", ungraded.toString() to "R0015")
        assertThat(checked.failures).isEqualTo(refused.failures)
        assertThat(checked.items).isEqualTo(refused.items)
        assertThat(checked.items).containsExactlyElementsOf(
            ids.zip(stops).map { (id, stop) ->
                ConfirmItemView(
                    id.toString(),
                    stop.stop.arsNo,
                    stop.stop.name,
                    if (id == ungraded) null else "SA",
                    STOP_PRICE,
                    "STOP",
                    fx.regionNameOf(stop),
                )
            },
        )
        assertThat(fx.regionNameOf(stops[4])).isNull()
        assertThat(passingCheck.confirmed to passingCheck.confirmGroupId).isEqualTo(true to null)
        assertThat(passingCheck.failures).isEmpty()
        assertThat(passingCheck.items.map { it.bookingId }).containsExactly(ok.toString(), rival.toString(), unknownRegion.toString())
        assertThat(savedNothing).isEqualTo(before)
        assertThat(ids.map(fx::snapshot)).isEqualTo(before)
        assertThat(ids.map(fx::itemCountOf)).containsOnly(0L)
        assertThat(fx.groupCount(agency.id)).isZero()
        assertThat(fx.audits(admin.member.id)).isEmpty()
        assertThat(listOf(failingCheck, failingConfirm).map { it.body() }).allSatisfy {
            assertThat(it).doesNotContain("A0057", "OUT_OF_ZONE")
        }
    }

    @Test
    fun `미리 확인 뒤에 계약이 생기면 확정이 거절한다`() {
        val agency = fx.agency()
        val stop = fx.stop()
        val id = fx.book(agency.id, fx.partner(agency.id).id, stop).single()
        fx.approveDirectly(id)
        val checked = fx.reply(fx.checkConfirm(master.headers, listOf(id)))
        fx.contract(stop, fx.startOf(fx.periodStart()), fx.startOf(fx.periodEnd()))

        val codes = fx.failureCodes(fx.confirm(master.headers, listOf(id)))

        assertThat(checked.confirmed).isTrue()
        assertThat(codes).containsExactly(id.toString() to "R0008")
        assertThat(fx.snapshot(id).status to fx.snapshot(id).confirmGroupId).isEqualTo(ReservationStatus.APPROVED to null)
    }

    @Test
    fun `만료 시각이 지났지만 아직 정리되지 않은 가부킹 완료도 확정되고 만료가 없어진다`() {
        fx.holdDays(10)
        val agency = fx.agency()
        val id = fx.book(agency.id, fx.partner(agency.id).id, fx.stop()).single()
        fx.approveDirectly(id)
        fx.setHoldExpiresAt(id, OffsetDateTime.now(KST).minusMinutes(1))

        val group = fx.confirmedGroup(fx.confirm(master.headers, listOf(id)))

        assertThat(fx.snapshot(id).let { Triple(it.status, it.holdExpiresAt, it.confirmGroupId) })
            .isEqualTo(Triple(ReservationStatus.CONFIRMED, null, group))
    }

    @ParameterizedTest
    @ValueSource(strings = ["confirm", "confirm/check"])
    fun `시작일이 어제이고 종료일이 시작일과 같으며 부킹일이 오래전이어도 받는다`(action: String) {
        val agency = fx.agency()
        val id = fx.book(agency.id, fx.partner(agency.id).id, fx.stop()).single()
        fx.approveDirectly(id)
        val yesterday = fx.today().minusDays(1)
        val bookingDate = fx.today().minusYears(2)

        val reply = fx.reply(
            fx.process(master.headers, action, fx.confirmBody(listOf(id), yesterday, yesterday, fx.defaultTarget.id, bookingDate, "MONTHLY")),
        )

        assertThat(reply.confirmed to reply.failures).isEqualTo(true to emptyList<Any>())

        if (action == "confirm") {
            val group = fx.groupRow(UUID.fromString(reply.confirmGroupId))
            assertThat(
                listOf(group.bookingDate, group.contractStartDate, group.contractEndDate),
            ).containsExactly(bookingDate, yesterday, yesterday)
        }
    }

    @ParameterizedTest
    @ValueSource(strings = ["confirm", "confirm/check"])
    fun `기간과 계약 대상과 납부 방식과 회사가 어긋난 확정 요청은 요청 전체를 거절하고 아무것도 저장하지 않는다`(action: String) {
        val admin = api.admin()
        val agency = fx.agency()
        val another = fx.agency()
        val mine = fx.book(agency.id, fx.partner(agency.id).id, fx.stop()).single()
        val theirs = fx.book(another.id, fx.partner(another.id).id, fx.stop()).single()
        fx.approveDirectly(mine, theirs)
        val today = fx.today()
        val start = fx.periodStart()
        val target = fx.defaultTarget.id
        val inactive = fx.target(ContractTargetStatus.INACTIVE)
        val before = listOf(mine, theirs).map(fx::snapshot)
        fun send(
            ids: List<UUID>,
            from: LocalDate?,
            to: LocalDate?,
            targetId: UUID?,
            bookingDate: LocalDate? = today,
            paymentType: String? = "MONTHLY",
        ) = fx.process(admin.headers, action, fx.confirmBody(ids, from, to, targetId, bookingDate, paymentType))

        val rejected = listOf(
            send(listOf(mine), start, start.minusDays(1), target),
            send(listOf(mine), null, start, target),
            send(listOf(mine), start, null, target),
            send(listOf(mine), start, start, null),
            send(listOf(mine), start, start, target, bookingDate = null),
            send(listOf(mine), start, start, target, paymentType = null),
            send(listOf(mine), start, start, target, paymentType = "WEEKLY"),
            send(listOf(mine), start, start, UUID.randomUUID()),
            send(listOf(mine), start, start, inactive.id),
            send(listOf(mine, theirs), start, start, target),
            send(listOf(mine, UUID.randomUUID(), theirs), start, start, target),
        ).map { it.statusCode() to api.code(it) }

        assertThat(rejected).containsExactly(
            400 to "00260",
            400 to "00260",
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

    @ParameterizedTest
    @ValueSource(strings = ["confirm", "confirm/check"])
    fun `items의 부킹이 bookingIds에 없거나 두 번 있거나 값이 틀리면 400이고 아무것도 저장하지 않는다`(action: String) {
        val admin = api.admin()
        val agency = fx.agency()
        val (first, second, outsider) = fx.book(agency.id, fx.partner(agency.id).id, fx.stop(), fx.stop(), fx.stop())
        fx.approveDirectly(first, second, outsider)
        val before = listOf(first, second, outsider).map(fx::snapshot)
        val itemSets = listOf(
            listOf(fx.item(outsider)),
            listOf(fx.item(first), fx.item(first)),
            listOf(fx.item(first, unitPrice = 0)),
            listOf(fx.item(first, unitPrice = -1)),
            listOf(fx.item(first, unitPrice = BigDecimal("1.5"))),
            listOf(fx.item(first, regionName = "가".repeat(101))),
            listOf(fx.item(first, notes = TestNotes(creativeNote = "가".repeat(501)))),
            listOf(fx.item(first, notes = TestNotes(reportNote = "가".repeat(501)))),
            listOf(fx.item(first, notes = TestNotes(replacementNote = "가".repeat(501)))),
            listOf(fx.item(first, notes = TestNotes(note = "가".repeat(501)))),
            listOf(mapOf("unitPrice" to 1000)),
        )

        val rejected = itemSets.map { items ->
            fx.process(
                admin.headers,
                action,
                fx.confirmBody(listOf(first, second), fx.periodStart(), fx.periodEnd(), fx.defaultTarget.id, fx.today(), "MONTHLY", items),
            )
        }

        assertThat(rejected.map { it.statusCode() to api.code(it) }).containsOnly(400 to "00260").hasSize(itemSets.size)
        assertThat(listOf(first, second, outsider).map(fx::snapshot)).isEqualTo(before)
        assertThat(fx.groupCount(agency.id)).isZero()
        assertThat(fx.audits(admin.member.id)).isEmpty()
    }

    @Test
    fun `items에 넣은 단가와 글자 칸은 그 부킹 줄에 들어가고 지역은 정류장에 없을 때만 쓰며 items에 없는 부킹은 자동으로 채운 값을 쓴다`() {
        val agency = fx.agency()
        val stops = listOf(fx.stop(), fx.stop(region = null), fx.stop(region = null), fx.stop())
        val (manual, regionless, empty, auto) = fx.book(agency.id, fx.partner(agency.id).id, *stops.toTypedArray())
        fx.approveDirectly(manual, regionless, empty, auto)
        val longest = TestNotes("가".repeat(500), "나".repeat(500), "다".repeat(500), "라".repeat(500))
        val items = listOf(
            fx.item(manual, unitPrice = 1, regionName = "가".repeat(100), notes = longest),
            fx.item(regionless, regionName = "직접 넣은 지역"),
        )

        val reply = fx.reply(fx.confirm(master.headers, listOf(manual, regionless, empty, auto), items = items))
        val group = UUID.fromString(reply.confirmGroupId)

        assertThat(reply.confirmed).isTrue()
        assertThat(reply.items.map { Triple(it.unitPrice, it.unitPriceSource, it.regionName) }).containsExactly(
            Triple(1L, "MANUAL", fx.regionNameOf(stops[0])),
            Triple(STOP_PRICE, "STOP", "직접 넣은 지역"),
            Triple(STOP_PRICE, "STOP", null),
            Triple(STOP_PRICE, "STOP", fx.regionNameOf(stops[3])),
        )
        val rows = fx.itemRows(group)
        assertThat(
            listOf(manual, regionless, empty, auto).map {
                rows.getValue(it).let { row -> Triple(row.unitPrice, row.unitPriceSource, row.regionName) }
            },
        )
            .containsExactly(
                Triple(1L, UnitPriceSource.MANUAL, fx.regionNameOf(stops[0])),
                Triple(STOP_PRICE, UnitPriceSource.STOP, "직접 넣은 지역"),
                Triple(STOP_PRICE, UnitPriceSource.STOP, null),
                Triple(STOP_PRICE, UnitPriceSource.STOP, fx.regionNameOf(stops[3])),
            )
        assertThat(listOf(manual, regionless, empty, auto).map { rows.getValue(it).notes })
            .containsExactly(longest, TestNotes(), TestNotes(), TestNotes())
    }

    @Test
    fun `확정한 부킹 셋 중 둘의 기간과 대상을 고치면 그 둘만 새 그룹과 앞 줄을 복사한 새 줄로 옮겨지고 앞 그룹과 앞 줄은 그대로다`() {
        val admin = api.admin()
        val agency = fx.agency()
        val stops = List(3) { fx.stop() }
        val ids = fx.book(agency.id, fx.partner(agency.id).id, *stops.toTypedArray())
        val (first, second, third) = ids
        fx.approveDirectly(*ids.toTypedArray())
        val oldTarget = fx.target()
        val newTarget = fx.target()
        val notes = markedNotes()
        val previous = fx.confirmedGroup(fx.confirm(master.headers, ids, targetId = oldTarget.id, items = listOf(fx.item(first, notes = notes))))
        val previousRow = fx.groupRow(previous)
        val previousItems = fx.itemRows(previous)
        val before = ids.map(fx::snapshot)
        fx.changeGrade(stops[0], "B")
        fx.setStopPrice(stops[0], 999_000L)
        fx.renameStop(stops[1], "바뀐 정류장 ${fx.token}")
        fx.changeRegion(stops[1], RIVAL_REGION)
        val start = fx.periodStart().plusDays(10)
        val end = fx.periodEnd().plusDays(10)
        val bookingDate = fx.today().minusDays(7)
        val body = fx.confirmBody(
            listOf(first, second),
            start,
            end,
            newTarget.id,
            bookingDate,
            "LUMP_SUM",
            listOf(fx.item(second, unitPrice = 222_000L, regionName = "고친 지역")),
        )

        val reply = fx.reply(fx.process(admin.headers, "confirm/update", body))
        val group = UUID.fromString(reply.confirmGroupId)

        assertThat(reply.confirmed to reply.failures).isEqualTo(true to emptyList<Any>())
        assertThat(reply.items).isEmpty()
        assertThat(group).isNotEqualTo(previous)
        assertThat(fx.groupRow(previous)).isEqualTo(previousRow)
        assertThat(fx.itemRows(previous)).isEqualTo(previousItems)
        assertThat(
            fx.groupRow(group),
        ).isEqualTo(GroupRow(agency.id, newTarget.id, bookingDate, start, end, PaymentPlan.LUMP_SUM, admin.member.id, previous))
        assertThat(fx.itemRows(group)).isEqualTo(
            mapOf(
                first to previousItems.getValue(first),
                second to
                    previousItems.getValue(second).copy(unitPrice = 222_000L, unitPriceSource = UnitPriceSource.MANUAL, regionName = "고친 지역"),
            ),
        )
        assertThat(ids.map(fx::snapshot)).containsExactly(
            before[0].copy(confirmGroupId = group, historyCount = before[0].historyCount + 1),
            before[1].copy(confirmGroupId = group, historyCount = before[1].historyCount + 1),
            before[2],
        )
        assertThat(listOf(first, second).map { fx.actionsOf(it).last() }).containsOnly(BookingAction.CONFIRM_UPDATED)
        assertThat(fx.actionsOf(third).last()).isEqualTo(BookingAction.CONFIRMED)
        val audit = fx.audits(admin.member.id).single()
        assertThat(listOf(audit.action, audit.targetType, audit.targetId))
            .containsExactly(AuditAction.PARTNER_BOOKING_CONFIRM_UPDATE, AuditTargetType.BOOKING_CONFIRM_GROUP, group.toString())
        val detail = api.json(audit.detail)
        val auditedKeys = listOf("groupId", "contractTargetId", "bookingDate")
        assertThat(detail.path("before").size()).isEqualTo(1)
        assertThat(auditedKeys.map { detail.path("before").path(0).path(it).asString() })
            .containsExactly(previous.toString(), oldTarget.id.toString(), previousRow.bookingDate.toString())
        assertThat(auditedKeys.map { detail.path("after").path(it).asString() })
            .containsExactly(group.toString(), newTarget.id.toString(), bookingDate.toString())
        assertThat(audit.detail).doesNotContain(oldTarget.name, newTarget.name, newTarget.businessNo, "222000", "고친 지역", *noteTexts(notes))
    }

    @Test
    fun `고칠 기간에 계약이 겹치거나 확정이 아닌 부킹이 섞이면 아무것도 바꾸지 않고 걸린 건을 돌려준다`() {
        val admin = api.admin()
        val agency = fx.agency()
        val overlapping = fx.stop()
        val (first, second, approvedOnly, pending) = fx.book(agency.id, fx.partner(agency.id).id, fx.stop(), overlapping, fx.stop(), fx.stop())
        fx.approveDirectly(first, second, approvedOnly)
        fx.confirmDirectly(first, second)
        val start = fx.periodEnd().plusDays(10)
        val end = start.plusDays(30)
        fx.contract(overlapping, fx.startOf(start).plusDays(5), fx.startOf(end).plusDays(5))
        val before = listOf(first, second, approvedOnly, pending).map(fx::snapshot)

        val overlapped = fx.reply(fx.updateConfirm(admin.headers, listOf(first, second), start, end))
        val mixed = fx.reply(fx.updateConfirm(admin.headers, listOf(first, approvedOnly, pending), start, end))

        assertThat(overlapped.confirmed to overlapped.confirmGroupId).isEqualTo(false to null)
        assertThat(overlapped.failures.map { it.bookingId to it.errorCode }).containsExactly(second.toString() to "R0008")
        assertThat(overlapped.failures.single().conflicts).hasSize(1)
        assertThat(mixed.confirmed to mixed.confirmGroupId).isEqualTo(false to null)
        assertThat(mixed.failures.map { it.bookingId to it.errorCode })
            .containsExactly(approvedOnly.toString() to "R0006", pending.toString() to "R0006")
        assertThat(listOf(first, second, approvedOnly, pending).map(fx::snapshot)).isEqualTo(before)
        assertThat(fx.groupCount(agency.id)).isEqualTo(1L)
        assertThat(fx.audits(admin.member.id)).isEmpty()
    }

    @Test
    fun `거래 중지된 회사와 등급과 단가가 없어진 정류장과 사용 중지된 대상도 대상을 바꾸지 않으면 지난 날짜로 고치고 대상은 바꿀 때만 확인한다`() {
        val admin = api.admin()
        val agency = fx.agency()
        val another = fx.agency()
        val stops = listOf(fx.stop(), fx.stop())
        val (first, second) = fx.book(agency.id, fx.partner(agency.id).id, *stops.toTypedArray())
        val foreign = fx.book(another.id, fx.partner(another.id).id, fx.stop()).single()
        val target = fx.target()
        fx.approveDirectly(first, second, foreign)
        fx.confirmDirectly(first, second, targetId = target.id)
        fx.confirmDirectly(foreign)
        fx.changeTarget(target.id, ContractTargetStatus.INACTIVE)
        api.changeAgency(agency.id, SalesAgencyStatus.INACTIVE)
        fx.removeGrade(stops[0])
        fx.setStopPrice(stops[0], null)
        val today = fx.today()
        val inactive = fx.target(ContractTargetStatus.INACTIVE)

        val group = fx.confirmedGroup(fx.updateConfirm(admin.headers, listOf(first), today.minusDays(1), today.plusDays(10), target.id))
        val before = listOf(second, foreign).map(fx::snapshot)
        val rejected = listOf(
            fx.updateConfirm(admin.headers, listOf(second), today, today.minusDays(1), target.id),
            fx.updateConfirm(admin.headers, listOf(second), today, today, UUID.randomUUID()),
            fx.updateConfirm(admin.headers, listOf(second), today, today, inactive.id),
            fx.updateConfirm(admin.headers, listOf(second, foreign), today, today, fx.defaultTarget.id),
            fx.updateConfirm(admin.headers, listOf(second), today, today, target.id, listOf(fx.item(foreign))),
            fx.updateConfirm(admin.headers, listOf(second), today, today, target.id, listOf(fx.item(second), fx.item(second))),
            fx.updateConfirm(admin.headers, listOf(second), today, today, target.id, listOf(fx.item(second, unitPrice = 0))),
            fx.updateConfirm(admin.headers, listOf(second), today, today, target.id, listOf(fx.item(second, regionName = "가".repeat(101)))),
        ).map { it.statusCode() to api.code(it) }

        assertThat(fx.groupRow(group).let { Triple(it.contractStartDate, it.contractTargetId, it.agencyId) })
            .isEqualTo(Triple(today.minusDays(1), target.id, agency.id))
        assertThat(fx.statusOf(first)).isEqualTo(ReservationStatus.CONFIRMED)
        assertThat(rejected).containsExactly(
            400 to "00260",
            404 to "R0018",
            409 to "R0019",
            400 to "R0021",
            400 to "00260",
            400 to "00260",
            400 to "00260",
            400 to "00260",
        )
        assertThat(listOf(second, foreign).map(fx::snapshot)).isEqualTo(before)
    }

    @Test
    fun `글자 칸 넷을 보낸 값으로 바꾸고 빠진 칸은 비우며 그룹과 이력은 그대로이고 감사 로그에는 바뀐 칸 이름만 남는다`() {
        val admin = api.admin()
        val agency = fx.agency()
        val (id, other) = fx.book(agency.id, fx.partner(agency.id).id, fx.stop(), fx.stop())
        fx.approveDirectly(id, other)
        val marker = UUID.randomUUID().toString().take(8)
        val old = TestNotes("creative-old-$marker", "report-same-$marker", "replacement-old-$marker", "note-same-$marker")
        val group = fx.confirmDirectly(id, other, notes = old)
        val before = fx.snapshot(id)
        val otherRow = fx.itemRow(group, other)
        val changed = TestNotes("creative-new-$marker", old.reportNote, null, old.note)

        val response = fx.updateNotes(admin.headers, id, changed)

        api.assertSuccess(response)
        val data = api.data(response)
        assertThat(listOf("groupId", "creativeNote", "reportNote", "replacementNote", "note").map { fx.textOrNull(data, it) })
            .containsExactly(group.toString(), changed.creativeNote, changed.reportNote, null, changed.note)
        assertThat(fx.itemRow(group, id).notes).isEqualTo(changed)
        assertThat(fx.itemRow(group, other)).isEqualTo(otherRow)
        assertThat(fx.snapshot(id)).isEqualTo(before)
        val audit = fx.audits(admin.member.id).single()
        assertThat(audit.action to audit.targetId).isEqualTo(AuditAction.PARTNER_BOOKING_CONFIRM_NOTES_UPDATE to id.toString())
        assertThat(fx.detailValues(audit.detail)).contains("creativeNote", "replacementNote").doesNotContain("reportNote", "note")
        assertThat(audit.detail).doesNotContain(*noteTexts(old), *noteTexts(changed))
    }

    @Test
    fun `글자 칸 수정은 확정이 아니면 R0006이고 없는 부킹과 회원 예약은 R0017이며 한 칸이라도 500자를 넘으면 400이다`() {
        val agency = fx.agency()
        val (approvedOnly, confirmed) = fx.book(agency.id, fx.partner(agency.id).id, fx.stop(), fx.stop())
        fx.approveDirectly(approvedOnly, confirmed)
        val group = fx.confirmDirectly(confirmed)
        val member = fx.memberReservation()
        val before = listOf(approvedOnly, confirmed).map(fx::snapshot)
        val longest = TestNotes("가".repeat(500), "나".repeat(500), "다".repeat(500), "라".repeat(500))
        val tooLong = listOf(
            longest.copy(creativeNote = "가".repeat(501)),
            longest.copy(reportNote = "나".repeat(501)),
            longest.copy(replacementNote = "다".repeat(501)),
            longest.copy(note = "라".repeat(501)),
        )

        val rejected = listOf(
            fx.updateNotes(master.headers, approvedOnly, TestNotes(note = "비고")),
            fx.updateNotes(master.headers, UUID.randomUUID(), TestNotes(note = "비고")),
            fx.updateNotes(master.headers, member, TestNotes(note = "비고")),
        ).map { it.statusCode() to api.code(it) }
        val oversized = tooLong.map { fx.updateNotes(master.headers, confirmed, it) }.map { it.statusCode() to api.code(it) }
        val unchanged = fx.itemRow(group, confirmed).notes
        val accepted = fx.updateNotes(master.headers, confirmed, longest)

        assertThat(rejected).containsExactly(400 to "R0006", 404 to "R0017", 404 to "R0017")
        assertThat(oversized).containsOnly(400 to "00260").hasSize(4)
        assertThat(unchanged).isEqualTo(TestNotes())
        api.assertSuccess(accepted)
        assertThat(fx.itemRow(group, confirmed).notes).isEqualTo(longest)
        assertThat(listOf(approvedOnly, confirmed).map(fx::snapshot)).isEqualTo(before)
    }

    @Test
    fun `되돌리면 건마다 가부킹 완료가 되고 만료가 없으며 정류장은 계속 잡혀 있고 결과와 감사 로그가 건마다 남는다`() {
        fx.holdDays(10)
        val admin = api.admin()
        val agency = fx.agency()
        val rival = fx.agency()
        val stops = List(4) { fx.stop() }
        val (first, second, kept, approvedOnly) = fx.book(agency.id, fx.partner(agency.id).id, *stops.toTypedArray())
        fx.approveDirectly(first, second, kept, approvedOnly)
        val group = fx.confirmDirectly(first, second, kept)
        val groupRow = fx.groupRow(group)
        val items = fx.itemRows(group)
        val before = listOf(first, second).map(fx::snapshot)
        val unknown = UUID.randomUUID()
        val reason = "광고주가 일정을 미룸"

        val response = fx.revert(admin.headers, listOf(first, approvedOnly, second, unknown), reason)

        assertThat(fx.codes(response)).containsExactly(
            first.toString() to null,
            approvedOnly.toString() to "R0006",
            second.toString() to null,
            unknown.toString() to "R0017",
        )
        assertThat(api.data(response).let { it.path("successCount").asInt() to it.path("failureCount").asInt() }).isEqualTo(2 to 2)
        assertThat(listOf(first, second).map(fx::snapshot)).containsExactlyElementsOf(
            before.map { it.copy(status = ReservationStatus.APPROVED, holdExpiresAt = null, historyCount = it.historyCount + 1) },
        )
        assertThat(listOf(first, second).map { fx.actionsOf(it).last() }).containsOnly(BookingAction.CONFIRM_REVERTED)
        assertThat(fx.ids(api.send("GET", "$BOOKING_PATH?confirmGroupId=$group", admin.headers))).containsExactly(kept.toString())
        val reverted = api.data(fx.detail(admin.headers, first)).path("booking")
        assertThat(fx.textOrNull(reverted, "status") to fx.textOrNull(reverted, "decisionReason")).isEqualTo("APPROVED" to reason)
        assertThat(reverted.has("confirmation")).isFalse()
        assertThat(fx.groupRow(group) to fx.itemRows(group)).isEqualTo(groupRow to items)
        val rivalCodes = fx.bookings.create(fx.command(rival.id, fx.partner(rival.id).id, stops.take(2))).items.map { it.errorCode }
        assertThat(rivalCodes).containsExactly("R0016", "R0016")
        assertThat(fx.audits(admin.member.id).map { it.action to it.targetId }).containsExactlyInAnyOrder(
            AuditAction.PARTNER_BOOKING_CONFIRM_REVERT to first.toString(),
            AuditAction.PARTNER_BOOKING_CONFIRM_REVERT to second.toString(),
        )
    }

    @Test
    fun `되돌린 뒤 가부킹 취소를 하면 정류장이 풀리고 되돌린 부킹은 다시 확정할 수 있다`() {
        val agency = fx.agency()
        val rival = fx.agency()
        val stops = List(2) { fx.stop() }
        val (released, again) = fx.book(agency.id, fx.partner(agency.id).id, *stops.toTypedArray())
        fx.approveDirectly(released, again)
        val previous = fx.confirmDirectly(released, again)

        val reverted = fx.codes(fx.revert(master.headers, listOf(released, again), "일정 다시 잡음"))
        val cancelled = fx.codes(fx.cancelApproval(master.headers, listOf(released), "광고주 요청"))
        val group = fx.confirmedGroup(fx.confirm(master.headers, listOf(again)))

        assertThat((reverted + cancelled).map { it.second }).containsOnlyNulls()
        assertThat(fx.statusOf(released)).isEqualTo(ReservationStatus.REJECTED)
        assertThat(
            fx.bookings.create(fx.command(rival.id, fx.partner(rival.id).id, stops.take(1))).items.map {
                it.errorCode
            },
        ).containsOnlyNulls()
        assertThat(group).isNotEqualTo(previous)
        assertThat(fx.snapshot(again).let { it.status to it.confirmGroupId }).isEqualTo(ReservationStatus.CONFIRMED to group)
        assertThat(fx.actionsOf(again).takeLast(2)).containsExactly(BookingAction.CONFIRM_REVERTED, BookingAction.CONFIRMED)
    }

    @Test
    fun `확정된 부킹은 승인과 반려와 가부킹 취소와 기한 변경이 R0006이고 파트너 취소는 R0004이며 아무것도 바뀌지 않는다`() {
        val agency = fx.agency()
        val requester = fx.partner(agency.id).id
        val id = fx.book(agency.id, requester, fx.stop()).single()
        fx.approveDirectly(id)
        fx.confirmDirectly(id)
        val before = fx.snapshot(id)

        val codes = listOf(
            fx.approve(master.headers, listOf(id)),
            fx.reject(master.headers, listOf(id), "반려 사유"),
            fx.cancelApproval(master.headers, listOf(id), "가부킹 취소 사유"),
            fx.hold(master.headers, listOf(id), OffsetDateTime.now(KST).plusDays(20)),
            fx.hold(master.headers, listOf(id), null),
        ).flatMap(fx::codes)

        assertThat(codes).containsOnly(id.toString() to "R0006").hasSize(5)
        assertThatThrownBy { fx.bookings.cancel(agency.id, requester, id) }
            .isInstanceOfSatisfying(BusinessException::class.java) { assertThat(it.result.code).isEqualTo("R0004") }
        assertThat(fx.snapshot(id)).isEqualTo(before)
    }

    @Test
    fun `다른 회사의 구역과 구역이 없는 곳과 지역을 모르는 정류장도 승인과 확정이 되고 응답 어디에도 구역 판정이 없다`() {
        val agency = fx.agency()
        fx.zone("PARTNER", fx.agency().id, RIVAL_REGION)
        fx.zone("STAFF", null, HOME_REGION)
        val stops = listOf(fx.stop(RIVAL_REGION), fx.stop(HOME_REGION), fx.stop(PartnerBookingAdminFixture.EMPTY_REGION), fx.stop(region = null))
        val ids = fx.book(agency.id, fx.partner(agency.id).id, *stops.toTypedArray())

        val responses = mutableListOf<HttpResponse<String>>()
        val approved = fx.codes(fx.approve(master.headers, ids).also(responses::add))
        val checked = fx.reply(fx.checkConfirm(master.headers, ids).also(responses::add))
        val group = fx.confirmedGroup(fx.confirm(master.headers, ids).also(responses::add))
        responses.add(fx.list(master.headers, "?agencyId=${agency.id}"))
        responses.add(fx.detail(master.headers, ids[0]))

        assertThat(approved.map { it.second }).containsOnlyNulls().hasSize(4)
        assertThat(checked.confirmed to checked.failures).isEqualTo(true to emptyList<Any>())
        assertThat(ids.map { fx.snapshot(it).let { snapshot -> snapshot.status to snapshot.confirmGroupId } })
            .containsOnly(ReservationStatus.CONFIRMED to group)
        assertThat(responses.map { it.body() }).allSatisfy { assertThat(it).doesNotContain("A0057", "OUT_OF_ZONE", "zoneJudgement") }
    }

    /** 감사 로그에서 찾을 수 있게 표시를 붙인 글자 칸 넷 */
    private fun markedNotes(): TestNotes {
        val marker = UUID.randomUUID().toString().take(8)

        return TestNotes("creative-$marker", "report-$marker", "replacement-$marker", "note-$marker")
    }

    private fun noteTexts(notes: TestNotes): Array<String> =
        listOfNotNull(notes.creativeNote, notes.reportNote, notes.replacementNote, notes.note).toTypedArray()
}
