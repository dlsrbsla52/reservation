package com.media.bus.app.security

import com.media.bus.app.web.BusAppContextTest
import com.media.bus.app.web.logIn
import com.media.bus.contract.entity.member.MemberType
import com.media.bus.contract.entity.member.Permission
import com.media.bus.contract.security.LoginSite
import com.media.bus.contract.security.MemberPrincipal
import com.media.bus.iam.auth.entity.MemberRoleTable
import com.media.bus.iam.auth.entity.RoleTable
import com.media.bus.iam.member.entity.MemberTable
import com.media.bus.iam.sales.entity.*
import com.media.bus.iam.sales.service.SalesCalendar
import org.assertj.core.api.Assertions.assertThat
import org.jetbrains.exposed.v1.jdbc.SchemaUtils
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
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.LocalDate
import java.util.*
import kotlin.random.Random

/** 판매자·수수료 요율 관리 API의 권한과 입력 검증을 실제 요청으로 확인한다 */
@BusAppContextTest
@DisplayName("판매자·수수료 요율 관리 API")
class SalesCommissionAdminApiTest {

    @Autowired
    private lateinit var sessionRepository: FindByIndexNameSessionRepository<MapSession>

    @Autowired
    private lateinit var transactionManager: PlatformTransactionManager

    @Autowired
    private lateinit var jsonMapper: JsonMapper

    @Value("\${local.server.port}")
    private var port: Int = 0

    private val http = HttpClient.newHttpClient()

    @BeforeEach
    fun createTables() {
        TransactionTemplate(transactionManager).executeWithoutResult {
            TransactionManager.current().exec("CREATE SCHEMA IF NOT EXISTS auth")
            SchemaUtils.create(
                MemberTable, RoleTable, MemberRoleTable, SalesAgencyTable, SellerTypePeriodTable, CommissionRateTableTable,
                CommissionPremiumDistrictVersionTable, CommissionPremiumDistrictTable, SalesAgencyRateTable,
            )
        }
    }

    @Test
    fun `ADMIN_USER는 대행사와 요율을 볼 수 없다`() {
        val login = logInAdmin(MemberType.ADMIN_USER)

        assertThat(call("GET", "/sales/agency", login).statusCode()).isEqualTo(403)
        assertThat(call("GET", "/commission/rate-table", login).statusCode()).isEqualTo(403)
        assertThat(call("DELETE", "/sales/seller/${UUID.randomUUID()}/type/${UUID.randomUUID()}", login).statusCode()).isEqualTo(403)
    }

    @Test
    fun `ADMIN_DEVELOPER는 대행사를 등록하고 요율을 조회하지만 요율 등록은 403이다`() {
        val login = logInAdmin(MemberType.ADMIN_DEVELOPER)
        val agency = call("POST", "/sales/agency", login, """{"name":"대행사-${UUID.randomUUID()}"}""")
        val agencyId = jsonMapper.readTree(agency.body()).path("data").path("id").asString()

        assertThat(agency.statusCode()).describedAs(agency.body()).isEqualTo(201)
        assertThat(call("GET", "/commission/rate-table", login).statusCode()).isEqualTo(200)
        assertThat(call("GET", "/commission/agency/$agencyId/rate", login).statusCode()).isEqualTo(200)
        assertThat(call("POST", "/commission/rate-table", login, incentiveBody(futureDate())).statusCode()).isEqualTo(403)
        assertThat(call("POST", "/commission/agency/$agencyId/rate", login, """{"rate":1.11,"effectiveFrom":"${futureDate()}"}""").statusCode())
            .isEqualTo(403)
        assertThat(call("POST", "/commission/premium-district", login, """{"effectiveFrom":"${futureDate()}","districts":[]}""").statusCode())
            .isEqualTo(403)
    }

    @Test
    fun `요율표는 필수 칸이 빠지거나 유형에 맞지 않거나 시작일이 이번 달 1일보다 앞서면 400이다`() {
        val login = logInAdmin(MemberType.ADMIN_MASTER)
        val date = futureDate()

        val missingBase = call("POST", "/commission/rate-table", login, """{"sellerType":"INCENTIVE","effectiveFrom":"$date","premiumRate":2.22}""")
        val salariedWithoutTier = call(
            "POST", "/commission/rate-table", login,
            """{"sellerType":"SALARIED","effectiveFrom":"$date","baseRate":1.11,"premiumRate":2.22,"lowTierCount":2}""",
        )
        val incentiveWithTier = call(
            "POST", "/commission/rate-table", login,
            """{"sellerType":"INCENTIVE","effectiveFrom":"$date","baseRate":1.11,"premiumRate":2.22,"lowTierRate":0.5}""",
        )
        val past = call("POST", "/commission/rate-table", login, incentiveBody(monthStart().minusDays(1)))
        val tooPrecise = call(
            "POST", "/commission/rate-table", login,
            """{"sellerType":"INCENTIVE","effectiveFrom":"$date","baseRate":1.111,"premiumRate":2.22}""",
        )

        assertThat(listOf(missingBase, salariedWithoutTier, incentiveWithTier, past, tooPrecise).map { it.statusCode() }).containsOnly(400)
        assertThat(code(missingBase)).isEqualTo("00260")
        assertThat(code(salariedWithoutTier)).isEqualTo("A0041")
        assertThat(code(incentiveWithTier)).isEqualTo("A0042")
        assertThat(code(past)).isEqualTo("A0040")
        assertThat(code(tooPrecise)).isEqualTo("00260")
    }

    @Test
    fun `이번 달 1일 시작 요율표는 받는다`() {
        val login = logInAdmin(MemberType.ADMIN_MASTER)

        val created = call("POST", "/commission/rate-table", login, incentiveBody(monthStart()))

        assertThat(created.statusCode()).describedAs(created.body()).isEqualTo(201)
        assertThat(jsonMapper.readTree(created.body()).path("data").path("effectiveFrom").asString()).isEqualTo(monthStart().toString())
    }

    @Test
    fun `기준일 조회는 새 판 시작일 전날에는 이전 판을 당일에는 새 판을 주고 같은 시작일로 다시 등록하면 그 판을 준다`() {
        val login = logInAdmin(MemberType.ADMIN_MASTER)
        val date = futureDate()
        val previous = created(call("POST", "/commission/rate-table", login, incentiveBody(date.minusDays(1))))
        val next = created(call("POST", "/commission/rate-table", login, incentiveBody(date)))

        val before = effectiveIncentiveId(login, date.minusDays(1).toString())
        val on = effectiveIncentiveId(login, date.toString())
        val corrected = created(call("POST", "/commission/rate-table", login, incentiveBody(date)))

        assertThat(before).isEqualTo(previous.path("id").asString())
        assertThat(on).isEqualTo(next.path("id").asString())
        assertThat(next.path("revision").asInt() to corrected.path("revision").asInt()).isEqualTo(1 to 2)
        assertThat(effectiveIncentiveId(login, date.toString())).isEqualTo(corrected.path("id").asString())
    }

    @Test
    fun `없는 대행사와 관리자가 아닌 회원은 거절한다`() {
        val login = logInAdmin(MemberType.ADMIN_MASTER)

        val agencyRate = call("POST", "/commission/agency/${UUID.randomUUID()}/rate", login, """{"rate":1.11,"effectiveFrom":"${futureDate()}"}""")
        val sellerType = call(
            "POST", "/sales/seller/${UUID.randomUUID()}/type", login, """{"sellerType":"INCENTIVE","effectiveFrom":"${futureDate()}"}""",
        )

        val cancel = call("DELETE", "/sales/seller/${UUID.randomUUID()}/type/${UUID.randomUUID()}", login)

        assertThat(agencyRate.statusCode() to code(agencyRate)).isEqualTo(404 to "A0035")
        assertThat(sellerType.statusCode() to code(sellerType)).isEqualTo(404 to "A0010")
        assertThat(cancel.statusCode() to code(cancel)).isEqualTo(404 to "A0010")
    }

    private fun effectiveIncentiveId(login: Map<String, String>, date: String): String? {
        val response = call("GET", "/commission/rate-table/effective?date=$date", login)
        assertThat(response.statusCode()).describedAs(response.body()).isEqualTo(200)
        return jsonMapper.readTree(response.body()).path("data").path("incentive").path("id").takeUnless { it.isMissingNode || it.isNull }?.asString()
    }

    private fun created(response: HttpResponse<String>): JsonNode {
        assertThat(response.statusCode()).describedAs(response.body()).isEqualTo(201)
        return jsonMapper.readTree(response.body()).path("data")
    }

    private fun incentiveBody(date: Any) = """{"sellerType":"INCENTIVE","effectiveFrom":"$date","baseRate":1.11,"premiumRate":2.22}"""

    private fun monthStart(): LocalDate = LocalDate.now(SalesCalendar.ZONE).withDayOfMonth(1)

    private fun futureDate(): LocalDate = LocalDate.now(SalesCalendar.ZONE).plusDays(1000L + Random.nextLong(100_000))

    private fun code(response: HttpResponse<String>): String = jsonMapper.readTree(response.body()).path("code").asString()

    private fun logInAdmin(type: MemberType): Map<String, String> = sessionRepository.logIn(
        MemberPrincipal(UUID.randomUUID(), type, true, setOf(Permission.READ, Permission.WRITE, Permission.MANAGE), LoginSite.ADMIN),
    )

    private fun call(method: String, path: String, login: Map<String, String>, body: String? = null): HttpResponse<String> {
        val publisher = body?.let { HttpRequest.BodyPublishers.ofString(it) } ?: HttpRequest.BodyPublishers.noBody()
        val request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:$port/api/v1/admin$path"))
            .header("Content-Type", "application/json")
            .method(method, publisher)
        login.forEach { (name, value) -> request.header(name, value) }
        return http.send(request.build(), HttpResponse.BodyHandlers.ofString())
    }
}
