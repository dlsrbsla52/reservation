package com.media.bus.app.security

import com.media.bus.app.support.GradePriceStandIn
import com.media.bus.app.support.GradePriceStandInConfig
import com.media.bus.app.support.PartnerApiFixture
import com.media.bus.app.support.PartnerApiTestConfig
import com.media.bus.app.support.PartnerBookingAdminFixture
import com.media.bus.app.support.PartnerBookingAdminFixture.Companion.STOP_PRICE
import com.media.bus.app.web.BusAppContextTest
import com.media.bus.reservation.booking.entity.enums.UnitPriceSource
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.context.ApplicationContext
import org.springframework.context.annotation.Import
import java.util.*

/** 요청 단가가 자동 단가(확정)나 지금 줄의 단가(확정 정보 수정)와 금액이 같으면 출처를 MANUAL로 바꾸지 않는지 실제 요청과 DB(H2)로 확인한다. 정류장 예외 단가는 DB에 소수 둘째 자리로 저장되고 요청은 정수다. 등급별 단가는 GradePriceStandIn이 준다 */
@BusAppContextTest
@Import(PartnerApiTestConfig::class, GradePriceStandInConfig::class)
@DisplayName("부킹 관리 요청 단가의 출처")
class AdminPartnerBookingPriceSourceSpecTest {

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
    fun `확정과 미리 확인은 요청 단가가 자동 단가와 같으면 자동 단가의 출처이고 1원이라도 다르면 MANUAL이다`() {
        gradePrices.put("SA", fx.today().minusDays(30), GRADE_PRICE)
        val agency = fx.agency()
        val stops = listOf(fx.stop(), fx.stop(), fx.stop(), fx.stop(price = null), fx.stop(price = null), fx.stop(price = null))
        val ids = fx.book(agency.id, fx.partner(agency.id).id, *stops.toTypedArray())
        fx.approveDirectly(*ids.toTypedArray())
        val prices = listOf(STOP_PRICE, STOP_PRICE + 1, STOP_PRICE - 1, GRADE_PRICE, GRADE_PRICE + 1, GRADE_PRICE - 1)
        val items = ids.zip(prices).map { (id, price) -> fx.item(id, unitPrice = price) }

        val checked = fx.reply(fx.checkConfirm(master.headers, ids, items = items))
        val confirmed = fx.reply(fx.confirm(master.headers, ids, items = items))

        val expected = listOf(
            STOP_PRICE to "STOP",
            STOP_PRICE + 1 to "MANUAL",
            STOP_PRICE - 1 to "MANUAL",
            GRADE_PRICE to "GRADE",
            GRADE_PRICE + 1 to "MANUAL",
            GRADE_PRICE - 1 to "MANUAL",
        )
        assertThat(checked.items.map { it.unitPrice to it.unitPriceSource }).containsExactlyElementsOf(expected)
        assertThat(confirmed.confirmed).isTrue()
        assertThat(confirmed.items.map { it.unitPrice to it.unitPriceSource }).containsExactlyElementsOf(expected)
        val rows = fx.itemRows(UUID.fromString(confirmed.confirmGroupId))
        assertThat(ids.map { rows.getValue(it).let { row -> row.unitPrice to row.unitPriceSource.name } }).containsExactlyElementsOf(expected)
    }

    @Test
    fun `확정 정보 수정은 요청 단가가 지금 줄의 단가와 같으면 지금 줄의 출처를 그대로 두고 다르면 MANUAL이다`() {
        gradePrices.put("SA", fx.today().minusDays(30), GRADE_PRICE)
        val agency = fx.agency()
        val stops = listOf(fx.stop(), fx.stop(), fx.stop(price = null), fx.stop(price = null), fx.stop(), fx.stop())
        val ids = fx.book(agency.id, fx.partner(agency.id).id, *stops.toTypedArray())
        val (stopSame, stopChanged, gradeSame, gradeChanged, manualSame) = ids
        val manualChanged = ids[5]
        fx.approveDirectly(*ids.toTypedArray())
        val manualItems = listOf(fx.item(manualSame, unitPrice = MANUAL_PRICE), fx.item(manualChanged, unitPrice = MANUAL_PRICE))
        val previous = fx.itemRows(fx.confirmedGroup(fx.confirm(master.headers, ids, items = manualItems)))
        fx.setStopPrice(stops[0], 999_000L)
        fx.setStopPrice(stops[1], STOP_PRICE + 1)
        gradePrices.clear()
        gradePrices.put("SA", fx.today().minusDays(30), GRADE_PRICE + 1)
        val start = fx.periodStart().plusDays(5)
        val requested = mapOf(
            stopSame to STOP_PRICE,
            stopChanged to STOP_PRICE + 1,
            gradeSame to GRADE_PRICE,
            gradeChanged to GRADE_PRICE + 1,
            manualSame to MANUAL_PRICE,
            manualChanged to MANUAL_PRICE - 1,
        )

        val group = fx.confirmedGroup(
            fx.updateConfirm(
                master.headers,
                ids,
                start,
                start.plusDays(30),
                items = ids.map { fx.item(it, unitPrice = requested.getValue(it)) },
            ),
        )

        assertThat(ids.map { previous.getValue(it).unitPriceSource }).containsExactly(
            UnitPriceSource.STOP,
            UnitPriceSource.STOP,
            UnitPriceSource.GRADE,
            UnitPriceSource.GRADE,
            UnitPriceSource.MANUAL,
            UnitPriceSource.MANUAL,
        )
        val rows = fx.itemRows(group)
        assertThat(ids.map { rows.getValue(it).let { row -> row.unitPrice to row.unitPriceSource } }).containsExactly(
            STOP_PRICE to UnitPriceSource.STOP,
            STOP_PRICE + 1 to UnitPriceSource.MANUAL,
            GRADE_PRICE to UnitPriceSource.GRADE,
            GRADE_PRICE + 1 to UnitPriceSource.MANUAL,
            MANUAL_PRICE to UnitPriceSource.MANUAL,
            MANUAL_PRICE - 1 to UnitPriceSource.MANUAL,
        )
    }

    private companion object {

        const val GRADE_PRICE = 140_000L

        const val MANUAL_PRICE = 170_000L
    }
}
