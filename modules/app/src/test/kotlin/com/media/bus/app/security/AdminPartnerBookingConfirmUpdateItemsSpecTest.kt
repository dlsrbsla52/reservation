package com.media.bus.app.security

import com.media.bus.app.support.ConfirmItemView
import com.media.bus.app.support.ItemRow
import com.media.bus.app.support.PartnerApiFixture
import com.media.bus.app.support.PartnerApiTestConfig
import com.media.bus.app.support.PartnerBookingAdminFixture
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

/** 확정 정보 수정이 성공하면 응답 items에 부킹마다 수정 뒤 새 확정 줄의 값을 요청 순서로 담는지 실제 요청과 DB(H2)로 확인한다 */
@BusAppContextTest
@Import(PartnerApiTestConfig::class)
@DisplayName("부킹 관리 확정 정보 수정의 items")
class AdminPartnerBookingConfirmUpdateItemsSpecTest {

    @Autowired
    private lateinit var api: PartnerApiFixture

    @Autowired
    private lateinit var context: ApplicationContext

    private val fx by lazy { PartnerBookingAdminFixture(api, context) }
    private val master by lazy { api.admin() }

    @BeforeEach
    fun setUp() = fx.prepare()

    @Test
    fun `확정 정보 수정에 성공하면 items는 요청 순서로 부킹마다 하나이고 새 확정 줄의 값이며 관리자 상세의 확정 정보와 같다`() {
        val agency = fx.agency()
        val stops = listOf(fx.stop(), fx.stop(), fx.stop(region = null))
        val (kept, repriced, regioned) = fx.book(agency.id, fx.partner(agency.id).id, *stops.toTypedArray())
        fx.approveDirectly(kept, repriced, regioned)
        val previous = fx.itemRows(fx.confirmedGroup(fx.confirm(master.headers, listOf(kept, repriced, regioned))))
        val region = "지역-${UUID.randomUUID().toString().take(8)}"
        val order = listOf(regioned, kept, repriced)
        val start = fx.periodStart().plusDays(3)
        val items = listOf(fx.item(repriced, unitPrice = NEW_PRICE), fx.item(regioned, regionName = region))

        val reply = fx.reply(fx.updateConfirm(master.headers, order, start, start.plusDays(40), items = items))

        assertThat(previous.getValue(regioned).regionName).describedAs("지역 이름이 없는 정류장").isNull()
        assertThat(previous.getValue(repriced).unitPrice).isNotEqualTo(NEW_PRICE)
        assertThat(reply.confirmed to reply.failures).isEqualTo(true to emptyList<Any>())
        val rows = fx.itemRows(UUID.fromString(checkNotNull(reply.confirmGroupId)))
        assertThat(rows).isEqualTo(
            mapOf(
                kept to previous.getValue(kept),
                repriced to previous.getValue(repriced).copy(unitPrice = NEW_PRICE, unitPriceSource = UnitPriceSource.MANUAL),
                regioned to previous.getValue(regioned).copy(regionName = region),
            ),
        )
        assertThat(reply.items).containsExactlyElementsOf(order.map { view(it, rows.getValue(it)) })
        assertThat(order.map(::detailConfirmation)).containsExactlyElementsOf(
            reply.items.map { listOf(it.grade, it.unitPrice?.toString(), it.unitPriceSource, it.regionName) },
        )
    }

    private fun view(bookingId: UUID, row: ItemRow) = ConfirmItemView(
        bookingId = bookingId.toString(),
        arsNo = row.arsNo,
        stopName = row.stopName,
        grade = row.grade,
        unitPrice = row.unitPrice,
        unitPriceSource = row.unitPriceSource.name,
        regionName = row.regionName,
    )

    /** 관리자 상세의 확정 정보에서 등급, 단가, 출처, 지역을 읽는다 */
    private fun detailConfirmation(bookingId: UUID): List<String?> {
        val confirmation = api.data(fx.detail(master.headers, bookingId)).path("booking").path("confirmation")

        return listOf(
            fx.textOrNull(confirmation, "grade"),
            fx.wonOrNull(confirmation, "unitPrice")?.toString(),
            fx.textOrNull(confirmation, "unitPriceSource"),
            fx.textOrNull(confirmation, "regionName"),
        )
    }

    private companion object {

        const val NEW_PRICE = 150_000L
    }
}
