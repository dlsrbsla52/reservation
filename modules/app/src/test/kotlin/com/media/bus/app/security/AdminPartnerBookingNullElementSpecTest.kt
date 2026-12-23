package com.media.bus.app.security

import com.media.bus.app.support.KST
import com.media.bus.app.support.PartnerApiFixture
import com.media.bus.app.support.PartnerApiTestConfig
import com.media.bus.app.support.PartnerBookingAdminFixture
import com.media.bus.app.web.BusAppContextTest
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.context.ApplicationContext
import org.springframework.context.annotation.Import
import tools.jackson.databind.json.JsonMapper
import java.time.LocalDate
import java.time.OffsetDateTime
import java.util.*

/** 부킹 관리 처리 요청의 bookingIds와 items에 null 원소가 있으면 500이 아니라 400이고 아무것도 바뀌지 않는지 실제 요청과 DB(H2)로 확인한다 */
@BusAppContextTest
@Import(PartnerApiTestConfig::class)
@DisplayName("부킹 관리 요청 목록의 null 원소")
class AdminPartnerBookingNullElementSpecTest {

    @Autowired
    private lateinit var api: PartnerApiFixture

    @Autowired
    private lateinit var context: ApplicationContext

    private val fx by lazy { PartnerBookingAdminFixture(api, context) }
    private val jsonMapper: JsonMapper get() = context.getBean(JsonMapper::class.java)

    @BeforeEach
    fun setUp() = fx.prepare()

    @ParameterizedTest
    @ValueSource(strings = ["approve", "reject", "cancel-approval", "confirm/check", "confirm", "confirm/update", "confirm/revert", "hold"])
    fun `bookingIds에 null 원소가 있으면 400 00260이고 함께 보낸 부킹도 바뀌지 않는다`(action: String) {
        val admin = api.admin()
        val agency = fx.agency()
        val id = fx.book(agency.id, fx.partner(agency.id).id, fx.stop()).single()
        prepare(action, id)
        val before = fx.snapshot(id)
        val groups = fx.groupCount(agency.id)

        val responses = listOf(listOf(null), listOf(id.toString(), null)).map { bookingIds ->
            fx.process(admin.headers, action, body(action, bookingIds))
        }

        assertThat(responses.map { it.statusCode() to api.code(it) }).describedAs(responses.joinToString { it.body() })
            .containsExactly(400 to "00260", 400 to "00260")
        assertThat(fx.snapshot(id)).isEqualTo(before)
        assertThat(fx.groupCount(agency.id)).isEqualTo(groups)
        assertThat(fx.audits(admin.member.id)).isEmpty()
    }

    @ParameterizedTest
    @ValueSource(strings = ["confirm/check", "confirm", "confirm/update"])
    fun `items에 null 원소가 있으면 400 00260이고 부킹이 바뀌지 않는다`(action: String) {
        val admin = api.admin()
        val agency = fx.agency()
        val id = fx.book(agency.id, fx.partner(agency.id).id, fx.stop()).single()
        prepare(action, id)
        val before = fx.snapshot(id)
        val groups = fx.groupCount(agency.id)
        val itemLists = listOf(listOf(null), listOf(mapOf("bookingId" to id.toString()), null))

        val responses = itemLists.map { items -> fx.process(admin.headers, action, body(action, listOf(id.toString()), items)) }

        assertThat(responses.map { it.statusCode() to api.code(it) }).describedAs(responses.joinToString { it.body() })
            .containsExactly(400 to "00260", 400 to "00260")
        assertThat(fx.snapshot(id)).isEqualTo(before)
        assertThat(fx.groupCount(agency.id)).isEqualTo(groups)
        assertThat(fx.audits(admin.member.id)).isEmpty()
    }

    /** 동작이 받는 상태로 만든다. 승인과 반려는 신청 그대로, 확정 정보 수정과 되돌리기는 확정, 나머지는 가부킹 완료다 */
    private fun prepare(action: String, id: UUID) {
        when (action) {
            "approve", "reject" -> Unit
            "cancel-approval", "hold", "confirm/check", "confirm" -> fx.approveDirectly(id)
            "confirm/update", "confirm/revert" -> {
                fx.approveDirectly(id)
                fx.confirmDirectly(id)
            }

            else -> throw IllegalArgumentException(action)
        }
    }

    /** null 원소를 그대로 담은 요청 본문. 나머지 칸은 null 원소가 없으면 받아들여지는 값이다 */
    private fun body(
        action: String,
        bookingIds: List<String?>,
        items: List<Map<String, String>?>? = null,
    ): String {
        val fields = when (action) {
            "approve" -> mapOf("reason" to "확인함")
            "reject", "cancel-approval", "confirm/revert" -> mapOf("reason" to "처리 사유")
            "hold" -> mapOf("holdExpiresAt" to OffsetDateTime.now(KST).plusDays(20).toString())
            "confirm/check", "confirm" -> confirmFields(fx.periodStart())
            "confirm/update" -> confirmFields(fx.periodStart().plusDays(5))
            else -> throw IllegalArgumentException(action)
        }
        val body = buildMap<String, Any?> {
            put("bookingIds", bookingIds)
            putAll(fields)
            items?.let { put("items", it) }
        }

        return jsonMapper.writeValueAsString(body)
    }

    private fun confirmFields(start: LocalDate): Map<String, String> = mapOf(
        "contractTargetId" to fx.defaultTarget.id.toString(),
        "bookingDate" to fx.today().toString(),
        "contractStartDate" to start.toString(),
        "contractEndDate" to start.plusDays(59).toString(),
        "paymentType" to "MONTHLY",
    )
}
