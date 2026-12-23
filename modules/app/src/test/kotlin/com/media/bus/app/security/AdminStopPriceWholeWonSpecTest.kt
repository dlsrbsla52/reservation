package com.media.bus.app.security

import com.media.bus.app.support.PartnerApiFixture
import com.media.bus.app.support.PartnerApiTestConfig
import com.media.bus.app.support.newTestStop
import com.media.bus.app.support.save
import com.media.bus.app.web.BusAppContextTest
import com.media.bus.stop.entity.StopPriceHistoryTable
import com.media.bus.stop.entity.StopPriceTable
import org.assertj.core.api.Assertions.assertThat
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.SchemaUtils
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.context.annotation.Import
import java.math.BigDecimal
import java.net.http.HttpResponse
import java.util.*

/** 정류장 단가 등록과 수정이 정수 원만 받는지 실제 요청과 DB(H2)로 확인한다 */
@BusAppContextTest
@Import(PartnerApiTestConfig::class)
@DisplayName("정류장 단가의 원 단위")
class AdminStopPriceWholeWonSpecTest {

    @Autowired
    private lateinit var api: PartnerApiFixture

    private val master by lazy { api.admin() }

    @BeforeEach
    fun setUp() {
        api.prepareTables()
        api.inTransaction { SchemaUtils.create(StopPriceHistoryTable) }
    }

    @ParameterizedTest
    @ValueSource(strings = ["1000.5", "0.01"])
    fun `등록은 원 미만이 있는 단가를 400 00260으로 거절하고 단가와 이력을 저장하지 않는다`(price: String) {
        val stopId = newStop()

        val response = create(stopId, price)

        api.assertRejected(response, 400, "00260")
        assertThat(priceOf(stopId)).isNull()
        assertThat(historyCount(stopId)).isZero()
    }

    @ParameterizedTest
    @ValueSource(strings = ["1000.5", "0.01"])
    fun `수정은 원 미만이 있는 단가를 400 00260으로 거절하고 단가와 이력이 그대로다`(price: String) {
        val stopId = newStop()
        api.assertSuccess(create(stopId, "1200000"))
        val histories = historyCount(stopId)

        val response = update(stopId, price)

        api.assertRejected(response, 400, "00260")
        assertThat(priceOf(stopId)).isEqualByComparingTo("1200000")
        assertThat(historyCount(stopId)).isEqualTo(histories)
    }

    @Test
    fun `정수 원은 소수 자리 0이 붙어도 등록과 수정이 된다`() {
        val stopId = newStop()

        val created = create(stopId, "1200000.00")
        val createdPrice = priceOf(stopId)
        val updated = update(stopId, "1500000.00")

        api.assertSuccess(created)
        api.assertSuccess(updated)
        assertThat(createdPrice).isEqualByComparingTo("1200000")
        assertThat(priceOf(stopId)).isEqualByComparingTo("1500000")
    }

    private fun newStop(): UUID = api.inTransaction { newTestStop("테스트 정류장 ${UUID.randomUUID().toString().take(8)}").save() }

    private fun create(stopId: UUID, price: String): HttpResponse<String> =
        api.send("POST", "/admin/stop/price", master.headers, """{"stopId":"$stopId","unitPrice":$price}""")

    private fun update(stopId: UUID, price: String): HttpResponse<String> =
        api.send("PUT", "/admin/stop/$stopId/price", master.headers, """{"unitPrice":$price}""")

    /** 저장된 정류장 단가. 없으면 null이다 */
    private fun priceOf(stopId: UUID): BigDecimal? = api.inTransaction {
        listOfNotNull(StopPriceTable.selectAll().where { StopPriceTable.stopId eq stopId }.singleOrNull()?.get(StopPriceTable.unitPrice))
    }.singleOrNull()

    private fun historyCount(stopId: UUID): Long =
        api.inTransaction { StopPriceHistoryTable.selectAll().where { StopPriceHistoryTable.stopId eq stopId }.count() }
}
