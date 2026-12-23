package com.media.bus.app.security

import com.media.bus.app.support.GradePriceStandIn
import com.media.bus.app.support.GradePriceStandInConfig
import com.media.bus.app.support.PartnerApiFixture
import com.media.bus.app.support.PartnerApiTestConfig
import com.media.bus.app.support.PartnerBookingAdminFixture
import com.media.bus.app.support.PartnerBookingAdminFixture.Companion.RIVAL_REGION
import com.media.bus.app.web.BusAppContextTest
import com.media.bus.iam.sales.entity.enums.SalesAgencyStatus
import com.media.bus.reservation.booking.entity.enums.UnitPriceSource
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.context.ApplicationContext
import org.springframework.context.annotation.Import
import java.util.*

/** 확정 단가의 우선순위(요청 → 정류장 예외 단가 → 등급별 단가), 단가 없음, 확정한 값의 보존, 건별 코드의 순서를 실제 요청과 DB(H2)로 확인한다. 등급별 단가는 확정 값 포트 자리의 GradePriceStandIn이 준다 */
@BusAppContextTest
@Import(PartnerApiTestConfig::class, GradePriceStandInConfig::class)
@DisplayName("부킹 관리 확정 단가")
class AdminPartnerBookingConfirmPriceSpecTest {

    @Autowired
    private lateinit var api: PartnerApiFixture

    @Autowired
    private lateinit var context: ApplicationContext

    @Autowired
    private lateinit var gradePrices: GradePriceStandIn

    private val fx by lazy { PartnerBookingAdminFixture(api, context) }
    private val master by lazy { api.admin() }

    @BeforeEach
    fun setUp() {
        fx.prepare()
        gradePrices.clear()
    }

    @Test
    fun `단가는 요청 값이 정류장 예외 단가보다 먼저이고 정류장 예외 단가가 등급별 단가보다 먼저이며 출처가 함께 저장된다`() {
        gradePrices.put("SA", fx.today().minusDays(30), GRADE_PRICE)
        val agency = fx.agency()
        val stops = listOf(fx.stop(price = 150_000L), fx.stop(price = 160_000L), fx.stop(price = null))
        val (manual, stopPrice, gradePrice) = fx.book(agency.id, fx.partner(agency.id).id, *stops.toTypedArray())
        fx.approveDirectly(manual, stopPrice, gradePrice)
        val ids = listOf(manual, stopPrice, gradePrice)
        val items = listOf(fx.item(manual, unitPrice = 170_000L))

        val checked = fx.reply(fx.checkConfirm(master.headers, ids, items = items))
        val confirmed = fx.reply(fx.confirm(master.headers, ids, items = items))
        val rows = fx.itemRows(UUID.fromString(confirmed.confirmGroupId))

        val expected = listOf(170_000L to "MANUAL", 160_000L to "STOP", GRADE_PRICE to "GRADE")
        assertThat(checked.confirmed).isTrue()
        assertThat(checked.items.map { it.unitPrice to it.unitPriceSource }).containsExactlyElementsOf(expected)
        assertThat(confirmed.items.map { it.unitPrice to it.unitPriceSource }).containsExactlyElementsOf(expected)
        assertThat(ids.map { rows.getValue(it).let { row -> row.unitPrice to row.unitPriceSource } }).containsExactly(
            170_000L to UnitPriceSource.MANUAL,
            160_000L to UnitPriceSource.STOP,
            GRADE_PRICE to UnitPriceSource.GRADE,
        )
    }

    @Test
    fun `등급별 단가는 오늘 적용되는 줄을 쓰고 확정 시작일이 앞날이어도 내일부터 적용되는 줄은 쓰지 않는다`() {
        val today = fx.today()
        gradePrices.put("SA", today.minusDays(1), 210_000L)
        gradePrices.put("SA", today, 220_000L)
        gradePrices.put("SA", today.plusDays(1), 230_000L)
        gradePrices.put("A", today.plusDays(1), 240_000L)
        val agency = fx.agency()
        val (startsToday, startsTomorrow) = fx.book(
            agency.id,
            fx.partner(agency.id).id,
            fx.stop(price = null),
            fx.stop(grade = "A", price = null),
        )
        fx.approveDirectly(startsToday, startsTomorrow)

        val checked = fx.reply(fx.checkConfirm(master.headers, listOf(startsToday, startsTomorrow), start = today.plusDays(30)))

        assertThat(checked.items.map { it.grade to it.unitPrice }).containsExactly("SA" to 220_000L, "A" to null)
        assertThat(checked.failures.map { it.bookingId to it.errorCode }).containsExactly(startsTomorrow.toString() to "R0020")
    }

    @Test
    fun `단가가 정해지지 않은 정류장이 하나라도 있으면 R0020이고 아무것도 확정하지 않으며 요청에 단가를 넣으면 확정된다`() {
        val admin = api.admin()
        val agency = fx.agency()
        val (priced, unpriced) = fx.book(agency.id, fx.partner(agency.id).id, fx.stop(), fx.stop(grade = "B", price = null))
        fx.approveDirectly(priced, unpriced)
        val before = listOf(priced, unpriced).map(fx::snapshot)

        val refused = fx.reply(fx.confirm(admin.headers, listOf(priced, unpriced)))
        val unchanged = listOf(priced, unpriced).map(fx::snapshot)
        val group = fx.confirmedGroup(
            fx.confirm(admin.headers, listOf(priced, unpriced), items = listOf(fx.item(unpriced, unitPrice = 180_000L))),
        )

        assertThat(refused.confirmed to refused.confirmGroupId).isEqualTo(false to null)
        assertThat(refused.failures.map { Triple(it.bookingId, it.errorCode, it.hasMessage) })
            .containsExactly(Triple(unpriced.toString(), "R0020", true))
        assertThat(refused.items.map { it.unitPrice to it.unitPriceSource })
            .containsExactly(PartnerBookingAdminFixture.STOP_PRICE to "STOP", null to null)
        assertThat(unchanged).isEqualTo(before)
        assertThat(fx.groupCount(agency.id)).isEqualTo(1L)
        assertThat(fx.itemRow(group, unpriced).let { it.unitPrice to it.unitPriceSource }).isEqualTo(180_000L to UnitPriceSource.MANUAL)
        assertThat(fx.audits(admin.member.id)).hasSize(1)
    }

    @Test
    fun `확정한 뒤 등급표와 단가와 정류장 이름과 지역을 바꿔도 저장된 값과 관리자 조회의 확정 정보는 그대로다`() {
        gradePrices.put("SA", fx.today().minusDays(10), GRADE_PRICE)
        val agency = fx.agency()
        val stops = listOf(fx.stop(), fx.stop(price = null))
        val (stopPriced, gradePriced) = fx.book(agency.id, fx.partner(agency.id).id, *stops.toTypedArray())
        fx.approveDirectly(stopPriced, gradePriced)
        val group = fx.confirmedGroup(fx.confirm(master.headers, listOf(stopPriced, gradePriced)))
        val rows = fx.itemRows(group)
        val shown = listOf(stopPriced, gradePriced).map { confirmationOf(it) }

        stops.forEach { fx.changeGrade(it, "B") }
        fx.setStopPrice(stops[0], 999_000L)
        fx.setStopPrice(stops[1], 888_000L)
        gradePrices.put("SA", fx.today(), 777_000L)
        stops.forEach { fx.renameStop(it, "바뀐 정류장 ${UUID.randomUUID().toString().take(8)}") }
        stops.forEach { fx.changeRegion(it, RIVAL_REGION) }

        assertThat(rows.getValue(stopPriced).let { Triple(it.grade, it.unitPrice, it.unitPriceSource) })
            .isEqualTo(Triple("SA", PartnerBookingAdminFixture.STOP_PRICE, UnitPriceSource.STOP))
        assertThat(rows.getValue(gradePriced).let { Triple(it.grade, it.unitPrice, it.unitPriceSource) })
            .isEqualTo(Triple("SA", GRADE_PRICE, UnitPriceSource.GRADE))
        assertThat(rows.map { it.value.stopName }).containsExactlyInAnyOrder(stops[0].stop.name, stops[1].stop.name)
        assertThat(fx.itemRows(group)).isEqualTo(rows)
        assertThat(listOf(stopPriced, gradePriced).map { confirmationOf(it) }).isEqualTo(shown)
        assertThat(shown.map { it.take(3) }).containsExactly(
            listOf("SA", PartnerBookingAdminFixture.STOP_PRICE.toString(), "STOP"),
            listOf("SA", GRADE_PRICE.toString(), "GRADE"),
        )
    }

    @Test
    fun `확정 정보 수정은 등급과 단가를 다시 읽지 않아 등급과 단가가 없어져도 되고 요청한 단가만 직접 입력으로 바꾼다`() {
        gradePrices.put("SA", fx.today().minusDays(10), GRADE_PRICE)
        val agency = fx.agency()
        val stops = listOf(fx.stop(price = null), fx.stop(price = null))
        val (kept, repriced) = fx.book(agency.id, fx.partner(agency.id).id, *stops.toTypedArray())
        fx.approveDirectly(kept, repriced)
        val previous = fx.confirmedGroup(fx.confirm(master.headers, listOf(kept, repriced)))
        val previousItems = fx.itemRows(previous)
        gradePrices.clear()
        fx.removeGrade(stops[0])
        fx.changeGrade(stops[1], "B")
        val start = fx.periodStart().plusDays(5)

        val group = fx.confirmedGroup(
            fx.updateConfirm(
                master.headers,
                listOf(kept, repriced),
                start,
                start.plusDays(30),
                items = listOf(fx.item(repriced, unitPrice = 190_000L)),
            ),
        )

        assertThat(fx.itemRows(group)).isEqualTo(
            mapOf(
                kept to previousItems.getValue(kept),
                repriced to previousItems.getValue(repriced).copy(unitPrice = 190_000L, unitPriceSource = UnitPriceSource.MANUAL),
            ),
        )
        assertThat(previousItems.values.map { it.grade to it.unitPrice }).containsOnly("SA" to GRADE_PRICE)
    }

    @Test
    fun `한 부킹이 여러 규칙에 걸리면 없음과 상태와 거래 중지와 등급과 단가와 계약 겹침의 순서로 먼저 걸린 코드 하나를 쓴다`() {
        val suspended = fx.agency()
        val active = fx.agency()
        val worst = List(4) { fx.stop(price = null) }
        val unpricedStop = fx.stop(price = null)
        val pricedStop = fx.stop()
        val (pendingStopped, approvedStopped) = fx.book(suspended.id, fx.partner(suspended.id).id, worst[0], worst[1])
        val (pendingActive, ungraded, unpriced, overlapping) =
            fx.book(active.id, fx.partner(active.id).id, worst[2], worst[3], unpricedStop, pricedStop)
        fx.approveDirectly(approvedStopped, ungraded, unpriced, overlapping)
        fx.removeGrade(*worst.toTypedArray())
        (worst + unpricedStop + pricedStop).forEach { fx.contract(it, fx.startOf(fx.periodStart()), fx.startOf(fx.periodEnd())) }
        api.changeAgency(suspended.id, SalesAgencyStatus.INACTIVE)
        val unknown = UUID.randomUUID()

        val suspendedCodes = fx.failureCodes(fx.confirm(master.headers, listOf(unknown, pendingStopped, approvedStopped)))
        val activeCodes = fx.failureCodes(fx.confirm(master.headers, listOf(pendingActive, ungraded, unpriced, overlapping)))

        assertThat(suspendedCodes).containsExactly(
            unknown.toString() to "R0017",
            pendingStopped.toString() to "R0006",
            approvedStopped.toString() to "A0063",
        )
        assertThat(activeCodes).containsExactly(
            pendingActive.toString() to "R0006",
            ungraded.toString() to "R0015",
            unpriced.toString() to "R0020",
            overlapping.toString() to "R0008",
        )
    }

    /** 관리자 상세의 확정 정보에서 등급, 단가, 출처, 표준 ID, 정류장 이름, 지역, 비고를 읽는다 */
    private fun confirmationOf(bookingId: UUID): List<String?> {
        val confirmation = api.data(fx.detail(master.headers, bookingId)).path("booking").path("confirmation")

        return listOf(
            fx.textOrNull(confirmation, "grade"),
            fx.wonOrNull(confirmation, "unitPrice")?.toString(),
            fx.textOrNull(confirmation, "unitPriceSource"),
            fx.textOrNull(confirmation, "regionName"),
            fx.textOrNull(confirmation, "note"),
            fx.textOrNull(confirmation, "groupId"),
        )
    }

    companion object {

        private const val GRADE_PRICE = 140_000L
    }
}
