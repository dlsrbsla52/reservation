package com.media.bus.app.security

import com.media.bus.app.web.BusAppContextTest
import com.media.bus.app.web.logIn
import com.media.bus.contract.entity.member.MemberType
import com.media.bus.contract.entity.member.Permission
import com.media.bus.contract.security.LoginSite
import com.media.bus.contract.security.MemberPrincipal
import com.media.bus.iam.audit.entity.AuditLogTable
import com.media.bus.reservation.contract.entity.ContractPricingDiscountTierTable
import com.media.bus.reservation.contract.entity.ContractPricingPlanRuleTable
import com.media.bus.reservation.contract.entity.ContractPricingPolicyTable
import com.media.bus.reservation.contract.pricing.DiscountTier
import com.media.bus.reservation.contract.pricing.PaymentPlan
import com.media.bus.reservation.contract.pricing.PlanTerms
import com.media.bus.reservation.contract.pricing.PricingRule
import com.media.bus.reservation.contract.service.ContractPricingPolicyService
import org.assertj.core.api.Assertions.assertThat
import org.jetbrains.exposed.v1.jdbc.SchemaUtils
import org.jetbrains.exposed.v1.jdbc.deleteAll
import org.jetbrains.exposed.v1.jdbc.transactions.TransactionManager
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.beans.factory.annotation.Value
import org.springframework.session.FindByIndexNameSessionRepository
import org.springframework.session.MapSession
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper
import java.math.BigDecimal
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.LocalDate
import java.time.ZoneId
import java.util.*

/** 관리자 계약 판매 조건 API의 권한·적용 시작일·오류 코드를 실제 요청과 DB(H2)로 확인한다. 금액·비율·보너스 개월은 더미다 */
@BusAppContextTest
@DisplayName("관리자 계약 판매 조건 API")
class AdminContractPricingApiTest {

    @Autowired
    private lateinit var sessionRepository: FindByIndexNameSessionRepository<MapSession>

    @Autowired
    private lateinit var transactionManager: PlatformTransactionManager

    @Autowired
    private lateinit var pricingPolicyService: ContractPricingPolicyService

    @Autowired
    private lateinit var jsonMapper: JsonMapper

    @Value("\${local.server.port}")
    private var port: Int = 0

    private val http = HttpClient.newHttpClient()
    private val adminId = UUID.randomUUID()
    private val today = LocalDate.now(ZoneId.of("Asia/Seoul"))

    @BeforeEach
    fun setUp() {
        TransactionTemplate(transactionManager).executeWithoutResult {
            listOf("reservation", "audit").forEach { TransactionManager.current().exec("CREATE SCHEMA IF NOT EXISTS $it") }
            SchemaUtils.create(AuditLogTable, ContractPricingPolicyTable, ContractPricingPlanRuleTable, ContractPricingDiscountTierTable)
            ContractPricingDiscountTierTable.deleteAll()
            ContractPricingPlanRuleTable.deleteAll()
            ContractPricingPolicyTable.deleteAll()
        }
    }

    @Test
    fun `내일 적용할 판은 등록되고 오늘 적용할 판은 400 이다`() {
        val todayResponse = post(body(today))
        val tomorrow = post(body(today.plusDays(1)))

        assertError(todayResponse, 400, "C0022")
        assertThat(tomorrow.statusCode()).describedAs(tomorrow.body()).isEqualTo(200)
        val data = json(tomorrow).path("data")
        assertThat(data.path("state").asString()).isEqualTo("SCHEDULED")
        assertThat(data.path("effectiveFrom").asString()).isEqualTo(today.plusDays(1).toString())
        assertThat(data.path("createdBy").asString()).isEqualTo(adminId.toString())
        assertThat(data.path("plans").toNodeList().map { it.path("paymentPlan").asString() }).containsExactly("MONTHLY", "LUMP_SUM")
    }

    @Test
    fun `등록 응답의 금액과 할인율은 목록과 같은 자릿수다`() {
        val created = post(body(today.plusDays(1)))
        val listed = admin("GET", "/contract/pricing-policies")

        listOf(created.body(), listed.body()).forEach { body ->
            assertThat(body).contains(""""shortTermSurchargeMonthly":12345.00""", """"discountRate":3.00""", """"discountRate":0.00""")
        }
    }

    @Test
    fun `단기 할증 개월이 혜택 개월과 겹치면 400 이고 할증이 없으면 받는다`() {
        val overlapping = body(today.plusDays(1)).replace(""""shortTermMaxMonths":5""", """"shortTermMaxMonths":12""")
        val noSurcharge = overlapping.replace(""""shortTermSurchargeMonthly":12345""", """"shortTermSurchargeMonthly":0""")

        assertError(post(overlapping), 400, "C0027")
        assertThat(post(noSurcharge).statusCode()).isEqualTo(200)
    }

    @Test
    fun `목록은 적용 시작일이 늦은 순이고 오늘 기준 상태를 준다`() {
        saveDirectly(today.minusDays(30))
        saveDirectly(today)
        assertThat(post(body(today.plusDays(7))).statusCode()).isEqualTo(200)

        val items = json(admin("GET", "/contract/pricing-policies")).path("data")

        assertThat(items.toNodeList().map { it.path("effectiveFrom").asString() to it.path("state").asString() }).containsExactly(
            today.plusDays(7).toString() to "SCHEDULED",
            today.toString() to "CURRENT",
            today.minusDays(30).toString() to "SUPERSEDED",
        )
    }

    @Test
    fun `적용 예정 판만 지울 수 있다`() {
        val current = saveDirectly(today)
        val scheduledId = json(post(body(today.plusDays(1)))).path("data").path("id").asString()

        assertError(admin("DELETE", "/contract/pricing-policies/$current"), 409, "C0025")
        assertThat(admin("DELETE", "/contract/pricing-policies/$scheduledId").statusCode()).isEqualTo(200)
        assertError(admin("DELETE", "/contract/pricing-policies/$scheduledId"), 404, "C0023")
        assertThat(json(admin("GET", "/contract/pricing-policies")).path("data").toNodeList().map { it.path("id").asString() })
            .containsExactly(current.toString())
    }

    @Test
    fun `같은 적용 시작일을 다시 등록하면 409 다`() {
        assertThat(post(body(today.plusDays(3))).statusCode()).isEqualTo(200)

        assertError(post(body(today.plusDays(3))), 409, "C0026")
    }

    @Test
    fun `잘못된 할인 구간과 빠진 납부 방식은 400 이다`() {
        val notFromOne = body(today.plusDays(1)).replace(""""minPaidStops":1,"discountRate":0""", """"minPaidStops":2,"discountRate":0""")
        val descending = body(today.plusDays(1)).replace(""""minPaidStops":3,"discountRate":3""", """"minPaidStops":1,"discountRate":3""")
        val overHundred = body(today.plusDays(1)).replace(""""discountRate":11""", """"discountRate":100.5""")
        val monthlyOnly = body(today.plusDays(1), lumpSum = false)

        assertError(post(notFromOne), 400, "C0019")
        assertError(post(descending), 400, "C0019")
        assertError(post(overHundred), 400, "C0019")
        assertError(post(monthlyOnly), 400, "C0018")
        assertError(post(body(today.plusDays(1), paymentPlan = "QUARTERLY")), 400, "00260")
    }

    @Test
    fun `숫자 칸을 빼거나 목록에 null 을 넣으면 400 이다`() {
        val missingNotice = body(today.plusDays(1)).replace(""""terminationNoticeDays":17,""", "")
        val nullPlan = body(today.plusDays(1)).replace(""""plans":[""", """"plans":[null,""")

        assertError(post(missingNotice), 400, "00260")
        assertError(post(nullPlan), 400, "00260")
    }

    @Test
    fun `최고 관리자가 아니면 판매 조건을 보거나 바꿀 수 없다`() {
        val developer = sessionRepository.logIn(
            MemberPrincipal(UUID.randomUUID(), MemberType.ADMIN_DEVELOPER, true, ALL_PERMISSIONS, LoginSite.ADMIN),
        )
        val masterWithoutManage = sessionRepository.logIn(
            MemberPrincipal(UUID.randomUUID(), MemberType.ADMIN_MASTER, true, setOf(Permission.READ, Permission.WRITE), LoginSite.ADMIN),
        )

        assertThat(send("GET", "/api/v1/admin/contract/pricing-policies", null, developer).statusCode()).isEqualTo(403)
        assertThat(send("POST", "/api/v1/admin/contract/pricing-policies", body(today.plusDays(1)), developer).statusCode()).isEqualTo(403)
        assertThat(send("GET", "/api/v1/admin/contract/pricing-policies", null, masterWithoutManage).statusCode()).isEqualTo(403)
    }

    private fun body(
        effectiveFrom: LocalDate,
        lumpSum: Boolean = true,
        paymentPlan: String = "MONTHLY",
    ): String {
        val lumpSumPlan = """,{"paymentPlan":"LUMP_SUM","bonusMonths":5,"discountTiers":[{"minPaidStops":1,"discountRate":11}]}"""

        return """{"effectiveFrom":"$effectiveFrom","shortTermSurchargeMonthly":12345,"shortTermMaxMonths":5,
            "benefitMinMonths":12,"benefitMaxMonths":12,"freeDesignChangesPerYear":3,"terminationNoticeDays":17,
            "billingMonthsAfterTermination":2,"plans":[{"paymentPlan":"$paymentPlan","bonusMonths":3,"discountTiers":[
            {"minPaidStops":1,"discountRate":0},{"minPaidStops":3,"discountRate":3}]}${if (lumpSum) lumpSumPlan else ""}]}"""
    }

    /** 적용이 이미 시작된 판은 API로 만들 수 없으므로 서비스에 지난 날짜를 오늘로 넘겨 저장한다. */
    private fun saveDirectly(effectiveFrom: LocalDate): UUID {
        val rule = PricingRule(
            planTerms = PaymentPlan.entries.associateWith { PlanTerms(3, listOf(DiscountTier(1, BigDecimal("3")))) },
            shortTermSurchargeMonthly = BigDecimal.ZERO,
            shortTermMaxMonths = 0,
            benefitMinMonths = 12,
            benefitMaxMonths = 12,
            freeDesignChangesPerYear = 3,
            terminationNoticeDays = 17,
            billingMonthsAfterTermination = 2,
        )

        return pricingPolicyService.create(effectiveFrom, rule, adminId, effectiveFrom.minusDays(1)).id
    }

    private val session by lazy {
        sessionRepository.logIn(MemberPrincipal(adminId, MemberType.ADMIN_MASTER, true, ALL_PERMISSIONS, LoginSite.ADMIN))
    }

    private fun post(body: String) = admin("POST", "/contract/pricing-policies", body)

    private fun admin(
        method: String,
        path: String,
        body: String? = null,
    ) = send(method, "/api/v1/admin$path", body, session)

    private fun send(
        method: String,
        path: String,
        body: String?,
        headers: Map<String, String>,
    ): HttpResponse<String> {
        val publisher = body?.let { HttpRequest.BodyPublishers.ofString(it) } ?: HttpRequest.BodyPublishers.noBody()
        val request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:$port$path"))
            .header("Content-Type", "application/json")
            .method(method, publisher)
        headers.forEach { (name, value) -> request.header(name, value) }

        return http.send(request.build(), HttpResponse.BodyHandlers.ofString())
    }

    private fun json(response: HttpResponse<String>): JsonNode = jsonMapper.readTree(response.body())

    private fun assertError(
        response: HttpResponse<String>,
        status: Int,
        code: String,
    ) {
        assertThat(response.statusCode()).describedAs(response.body()).isEqualTo(status)
        assertThat(json(response).path("code").asString()).isEqualTo(code)
    }

    private companion object {

        val ALL_PERMISSIONS = setOf(Permission.READ, Permission.WRITE, Permission.MANAGE)
    }

    private fun JsonNode.toNodeList(): List<JsonNode> = (0 until size()).map { get(it) }
}
