package com.media.bus.app.security

import com.media.bus.app.support.PartnerApiFixture
import com.media.bus.app.support.PartnerApiTestConfig
import com.media.bus.app.support.PartnerBookingAdminFixture
import com.media.bus.app.web.BusAppContextTest
import com.media.bus.reservation.booking.entity.enums.UnitPriceSource
import com.media.bus.stop.entity.StopPriceTable
import org.assertj.core.api.Assertions.assertThat
import org.jetbrains.exposed.v1.jdbc.insert
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.context.ApplicationContext
import org.springframework.context.annotation.Import
import java.math.BigDecimal
import java.util.*

/** 이미 저장된 정류장 예외 단가에 원 미만이 있으면 확정 전체가 400이 아니라 그 건만 R0020인지 실제 요청과 DB(H2)로 확인한다. 그런 단가는 API로 넣을 수 없어 DB에 바로 넣는다 */
@BusAppContextTest
@Import(PartnerApiTestConfig::class)
@DisplayName("원 미만이 있는 정류장 예외 단가의 확정")
class AdminPartnerBookingFractionalStopPriceSpecTest {

    @Autowired
    private lateinit var api: PartnerApiFixture

    @Autowired
    private lateinit var context: ApplicationContext

    private val fx by lazy { PartnerBookingAdminFixture(api, context) }

    @BeforeEach
    fun setUp() = fx.prepare()

    @Test
    fun `정류장 예외 단가에 원 미만이 있으면 미리 확인과 확정이 200이고 그 건만 R0020이며 확정은 아무것도 저장하지 않는다`() {
        val admin = api.admin()
        val agency = fx.agency()
        val fractionalStop = fx.stop(price = null)
        api.inTransaction {
            StopPriceTable.insert {
                it[stopId] = fractionalStop.id
                it[unitPrice] = BigDecimal("123000.50")
                it[registeredById] = UUID.randomUUID()
            }
        }
        val ids = fx.book(agency.id, fx.partner(agency.id).id, fractionalStop, fx.stop())
        val fractional = ids.first()
        fx.approveDirectly(*ids.toTypedArray())
        val before = ids.map(fx::snapshot)

        val checked = fx.checkConfirm(admin.headers, ids)
        val confirmed = fx.confirm(admin.headers, ids)

        assertThat(listOf(checked, confirmed).map { it.statusCode() to api.code(it) }).describedAs(confirmed.body())
            .containsExactly(200 to "00000", 200 to "00000")
        assertThat(fx.failureCodes(checked)).containsExactly(fractional.toString() to "R0020")
        val refused = fx.reply(confirmed)
        assertThat(refused.confirmed to refused.confirmGroupId).isEqualTo(false to null)
        assertThat(refused.failures.map { it.bookingId to it.errorCode }).containsExactly(fractional.toString() to "R0020")
        assertThat(ids.map(fx::snapshot)).isEqualTo(before)
        assertThat(fx.groupCount(agency.id)).isZero()
    }

    @Test
    fun `원 미만이 있는 정류장 예외 단가의 부킹은 items에 정수 단가를 넣어 보내면 그 단가와 MANUAL로 확정된다`() {
        val agency = fx.agency()
        val fractionalStop = fx.stop(price = null)
        api.inTransaction {
            StopPriceTable.insert {
                it[stopId] = fractionalStop.id
                it[unitPrice] = BigDecimal("123000.50")
                it[registeredById] = UUID.randomUUID()
            }
        }
        val ids = fx.book(agency.id, fx.partner(agency.id).id, fractionalStop, fx.stop())
        val fractional = ids.first()
        fx.approveDirectly(*ids.toTypedArray())

        val group = fx.confirmedGroup(fx.confirm(api.admin().headers, ids, items = listOf(fx.item(fractional, unitPrice = 150_000L))))

        assertThat(fx.itemRow(group, fractional).let { it.unitPrice to it.unitPriceSource }).isEqualTo(150_000L to UnitPriceSource.MANUAL)
    }
}
