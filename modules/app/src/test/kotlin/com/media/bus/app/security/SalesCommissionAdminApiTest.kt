package com.media.bus.app.security

import com.media.bus.app.web.BusAppContextTest
import com.media.bus.app.web.logIn
import com.media.bus.app.web.seedTestRegions
import com.media.bus.contract.entity.member.MemberType
import com.media.bus.contract.entity.member.Permission
import com.media.bus.contract.security.LoginSite
import com.media.bus.contract.security.MemberPrincipal
import com.media.bus.iam.auth.entity.MemberRoleEntity
import com.media.bus.iam.auth.entity.MemberRoleTable
import com.media.bus.iam.auth.entity.RoleEntity
import com.media.bus.iam.auth.entity.RoleTable
import com.media.bus.iam.member.entity.MemberEntity
import com.media.bus.iam.member.entity.MemberTable
import com.media.bus.iam.sales.entity.*
import com.media.bus.iam.sales.service.SalesCalendar
import org.assertj.core.api.Assertions.assertThat
import org.jetbrains.exposed.v1.core.eq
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
            seedTestRegions()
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

        val missingBase =
            call("POST", "/commission/rate-table", login, """{"sellerType":"INCENTIVE","effectiveFrom":"$date","premiumRate":2.22}""")
        val salariedWithoutTier = call(
            "POST",
            "/commission/rate-table",
            login,
            """{"sellerType":"SALARIED","effectiveFrom":"$date","baseRate":1.11,"premiumRate":2.22,"lowTierCount":2}""",
        )
        val incentiveWithTier = call(
            "POST",
            "/commission/rate-table",
            login,
            """{"sellerType":"INCENTIVE","effectiveFrom":"$date","baseRate":1.11,"premiumRate":2.22,"lowTierRate":0.5}""",
        )
        val past = call("POST", "/commission/rate-table", login, incentiveBody(monthStart().minusDays(1)))
        val tooPrecise = call(
            "POST",
            "/commission/rate-table",
            login,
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

        val agencyRate =
            call("POST", "/commission/agency/${UUID.randomUUID()}/rate", login, """{"rate":1.11,"effectiveFrom":"${futureDate()}"}""")
        val sellerType = call(
            "POST",
            "/sales/seller/${UUID.randomUUID()}/type",
            login,
            """{"sellerType":"INCENTIVE","effectiveFrom":"${futureDate()}"}""",
        )

        val cancel = call("DELETE", "/sales/seller/${UUID.randomUUID()}/type/${UUID.randomUUID()}", login)

        assertThat(agencyRate.statusCode() to code(agencyRate)).isEqualTo(404 to "A0035")
        assertThat(sellerType.statusCode() to code(sellerType)).isEqualTo(404 to "A0010")
        assertThat(cancel.statusCode() to code(cancel)).isEqualTo(404 to "A0010")
    }

    @Test
    fun `판매자 목록은 ADMIN_DEVELOPER도 보고 ADMIN_USER는 403이다`() {
        assertThat(call("GET", "/sales/sellers", logInAdmin(MemberType.ADMIN_USER)).statusCode()).isEqualTo(403)
        assertThat(call("GET", "/sales/sellers", logInAdmin(MemberType.ADMIN_DEVELOPER)).statusCode()).isEqualTo(200)
    }

    @Test
    fun `판매자 목록은 활성 관리자를 기준일 유형과 다음 기간과 취소할 수 있는 기간과 함께 주고 유형 조건과 페이지를 따른다`() {
        val token = "s${UUID.randomUUID().toString().take(8)}"
        val seller = saveMember(MemberType.ADMIN_USER, "$token-a")
        val idle = saveMember(MemberType.ADMIN_MASTER, "$token-b")
        saveMember(MemberType.MEMBER, "$token-c")
        val login = logInAdmin(MemberType.ADMIN_MASTER)
        val start = futureDate()
        val periodId = created(
            call("POST", "/sales/seller/$seller/type", login, """{"sellerType":"INCENTIVE","effectiveFrom":"$start"}"""),
        ).path("id").asString()

        val on = rows(call("GET", "/sales/sellers?keyword=$token&date=$start", login))
        val before = rows(call("GET", "/sales/sellers?keyword=$token&date=${start.minusDays(1)}", login))
        val incentive = rows(call("GET", "/sales/sellers?keyword=$token&date=$start&sellerType=INCENTIVE", login))
        val none = rows(call("GET", "/sales/sellers?keyword=$token&date=$start&sellerType=NONE", login))
        val firstPage = call("GET", "/sales/sellers?keyword=$token&size=1", login)

        assertThat(on.keys).containsExactlyInAnyOrder(seller.toString(), idle.toString())
        val row = on.getValue(seller.toString())
        assertThat(listOf("periodId", "sellerType", "effectiveFrom", "cancellablePeriodId").map { row.path(it).asString() })
            .containsExactly(periodId, "INCENTIVE", start.toString(), periodId)
        assertThat(listOf("loginId", "email", "memberName", "memberType", "status", "createdAt")).allMatch { row.hasNonNull(it) }
        assertThat(row.has("phoneNumber")).isFalse()
        assertThat(on.getValue(idle.toString()).hasNonNull("sellerType")).isFalse()
        val waiting = before.getValue(seller.toString())
        assertThat(waiting.hasNonNull("periodId")).isFalse()
        assertThat(waiting.path("nextPeriod").path("id").asString() to waiting.path("nextPeriod").path("sellerType").asString())
            .isEqualTo(periodId to "INCENTIVE")
        assertThat(incentive.keys).containsExactly(seller.toString())
        assertThat(none.keys).containsExactly(idle.toString())
        val page = jsonMapper.readTree(firstPage.body()).path("data")
        assertThat(listOf(page.path("items").size(), page.path("totalCnt").asInt(), page.path("pageRows").asInt(), page.path("pageNum").asInt()))
            .containsExactly(1, 2, 1, 0)
        assertThat(call("GET", "/sales/sellers?sellerType=UNKNOWN", login).statusCode()).isEqualTo(400)
    }

    @Test
    fun `ADMIN_DEVELOPER와 ADMIN_USER는 요율 묶음을 등록할 수 없다`() {
        val body = """{"effectiveFrom":"${futureDate()}","premiumDistricts":[]}"""

        assertThat(call("POST", "/commission/policy-versions", logInAdmin(MemberType.ADMIN_DEVELOPER), body).statusCode()).isEqualTo(403)
        assertThat(call("POST", "/commission/policy-versions", logInAdmin(MemberType.ADMIN_USER), body).statusCode()).isEqualTo(403)
    }

    @Test
    fun `요율 묶음은 하나와 둘과 셋을 받아 만든 판만 주고 셋 다 없으면 400 A0047이다`() {
        val login = logInAdmin(MemberType.ADMIN_MASTER)
        val date = futureDate()

        val one = created(call("POST", "/commission/policy-versions", login, """{"effectiveFrom":"$date","premiumDistricts":[]}"""))
        val two =
            created(
                call("POST", "/commission/policy-versions", login, """{"effectiveFrom":"$date","incentive":$INCENTIVE,"salaried":$SALARIED}"""),
            )
        val three = created(
            call(
                "POST",
                "/commission/policy-versions",
                login,
                """{"effectiveFrom":"$date","reason":"더미","incentive":$INCENTIVE,"salaried":$SALARIED,""" +
                    """"premiumDistricts":[{"sidoCode":"11","sigunguCode":"11110"}]}""",
            ),
        )
        val empty = call("POST", "/commission/policy-versions", login, """{"effectiveFrom":"$date","reason":"더미"}""")

        assertThat(one.path("effectiveFrom").asString()).isEqualTo(date.toString())
        assertThat(one.hasNonNull("incentive") || one.hasNonNull("salaried")).isFalse()
        assertThat(one.path("premiumDistricts").path("districts").size()).isZero()
        assertThat(two.hasNonNull("premiumDistricts")).isFalse()
        assertThat(two.path("incentive").path("sellerType").asString() to two.path("salaried").path("sellerType").asString())
            .isEqualTo("INCENTIVE" to "SALARIED")
        assertThat(listOf("incentive", "salaried", "premiumDistricts").map { three.path(it).path("revision").asInt() }).containsOnly(2)
        assertThat(listOf("incentive", "salaried", "premiumDistricts").map { three.path(it).path("reason").asString() }).containsOnly("더미")
        assertThat(empty.statusCode() to code(empty)).isEqualTo(400 to "A0047")
    }

    @Test
    fun `요율 묶음의 판 하나라도 잘못되면 400이고 어느 판도 저장하지 않는다`() {
        val login = logInAdmin(MemberType.ADMIN_MASTER)
        val date = futureDate()
        val districts = """"premiumDistricts":[{"sidoCode":"11","sigunguCode":"11110"}]"""

        val salariedWithoutTier = call(
            "POST",
            "/commission/policy-versions",
            login,
            """{"effectiveFrom":"$date","incentive":$INCENTIVE,"salaried":{"baseRate":1.11,"premiumRate":2.22},$districts}""",
        )
        val tooPrecise = call(
            "POST",
            "/commission/policy-versions",
            login,
            """{"effectiveFrom":"$date","incentive":{"baseRate":1.111,"premiumRate":2.22},"salaried":$SALARIED,$districts}""",
        )
        val duplicated = call(
            "POST",
            "/commission/policy-versions",
            login,
            """{"effectiveFrom":"$date","incentive":$INCENTIVE,"premiumDistricts":[{"sidoCode":"11","sigunguCode":"11110"},{"sidoCode":"11","sigunguCode":"11110 "}]}""",
        )
        val past =
            call("POST", "/commission/policy-versions", login, """{"effectiveFrom":"${monthStart().minusDays(1)}","incentive":$INCENTIVE}""")

        assertThat(listOf(salariedWithoutTier, tooPrecise, duplicated, past).map { it.statusCode() to code(it) })
            .containsExactly(400 to "A0041", 400 to "00260", 400 to "A0043", 400 to "A0040")
        val rateTables = jsonMapper.readTree(call("GET", "/commission/rate-table", login).body()).path("data")
        val premiumVersions = jsonMapper.readTree(call("GET", "/commission/premium-district", login).body()).path("data")
        assertThat((0 until rateTables.size()).map { rateTables[it].path("effectiveFrom").asString() }).doesNotContain(date.toString())
        assertThat((0 until premiumVersions.size()).map { premiumVersions[it].path("effectiveFrom").asString() }).doesNotContain(date.toString())
    }

    @Test
    fun `지역 목록은 ADMIN_DEVELOPER도 보고 단계와 상위 코드로 거르며 사용 안 함은 빼고 ADMIN_USER는 403이다`() {
        val login = logInAdmin(MemberType.ADMIN_DEVELOPER)

        val sido = regionCodes(call("GET", "/regions?level=SIDO", login))
        val seoul = call("GET", "/regions?level=SIGUNGU&parentCode=11", login)
        val badLevel = call("GET", "/regions?level=DONG", login)
        val badParent = call("GET", "/regions?parentCode=1", login)

        assertThat(sido).containsExactly("11", "41")
        assertThat(regionCodes(seoul)).containsExactly("11110", "11140")
        val first = jsonMapper.readTree(seoul.body()).path("data")[0]
        assertThat(
            listOf("code", "name", "level", "parentCode").map {
                first.path(it).asString()
            },
        ).containsExactly("11110", "종로구", "SIGUNGU", "11")
        assertThat(first.has("active")).isFalse()
        assertThat(badLevel.statusCode() to code(badLevel)).isEqualTo(400 to "00260")
        assertThat(badParent.statusCode() to code(badParent)).isEqualTo(400 to "S0022")
        assertThat(call("GET", "/regions", logInAdmin(MemberType.ADMIN_USER)).statusCode()).isEqualTo(403)
    }

    @Test
    fun `할증 자치구는 없는 코드나 상위가 다른 시도나 사용 안 함 지역이면 단건과 묶음 모두 400 A0048이고 저장하지 않는다`() {
        val login = logInAdmin(MemberType.ADMIN_MASTER)
        val date = futureDate()
        val invalid = listOf(
            """{"sidoCode":"11","sigunguCode":"11999"}""",
            """{"sidoCode":"41","sigunguCode":"11110"}""",
            """{"sidoCode":"11","sigunguCode":"11990"}""",
            """{"sidoCode":"서울특별시","sigunguCode":"종로구"}""",
        )

        val responses = invalid.flatMap { district ->
            listOf(
                call("POST", "/commission/premium-district", login, """{"effectiveFrom":"$date","districts":[$district]}"""),
                call(
                    "POST",
                    "/commission/policy-versions",
                    login,
                    """{"effectiveFrom":"$date","incentive":$INCENTIVE,"premiumDistricts":[$district]}""",
                ),
            )
        }
        val accepted = call(
            "POST",
            "/commission/premium-district",
            login,
            """{"effectiveFrom":"$date","districts":[{"sidoCode":"41","sigunguCode":"41110"},{"sidoCode":"11","sigunguCode":"11140"}]}""",
        )

        assertThat(responses.map { it.statusCode() to code(it) }).containsOnly(400 to "A0048")
        assertThat(created(accepted).path("districts").size()).isEqualTo(2)
        val rateTables = jsonMapper.readTree(call("GET", "/commission/rate-table", login).body()).path("data")
        assertThat((0 until rateTables.size()).map { rateTables[it].path("effectiveFrom").asString() }).doesNotContain(date.toString())
    }

    private fun regionCodes(response: HttpResponse<String>): List<String> {
        assertThat(response.statusCode()).describedAs(response.body()).isEqualTo(200)
        val data = jsonMapper.readTree(response.body()).path("data")

        return (0 until data.size()).map { data[it].path("code").asString() }
    }

    private fun rows(response: HttpResponse<String>): Map<String, JsonNode> {
        assertThat(response.statusCode()).describedAs(response.body()).isEqualTo(200)
        val items = jsonMapper.readTree(response.body()).path("data").path("items")

        return (0 until items.size()).associate { items[it].path("memberId").asString() to items[it] }
    }

    private fun saveMember(type: MemberType, loginId: String): UUID = TransactionTemplate(transactionManager).execute {
        val member = if (type.isAdmin) {
            MemberEntity.createAdmin(loginId, "encoded", "$loginId@example.com", "01012345678", "판매자")
        } else {
            MemberEntity.create(loginId, "encoded", "$loginId@example.com", "01012345678", null, "회원")
        }
        val role = RoleEntity.find { RoleTable.name eq type.name }.firstOrNull() ?: RoleEntity.create(type.name, type.displayName)
        MemberRoleEntity.create(member, role)
        member.id.value
    }

    private fun effectiveIncentiveId(login: Map<String, String>, date: String): String? {
        val response = call("GET", "/commission/rate-table/effective?date=$date", login)
        assertThat(response.statusCode()).describedAs(response.body()).isEqualTo(200)

        return jsonMapper.readTree(response.body()).path("data").path("incentive").path("id").takeUnless {
            it.isMissingNode || it.isNull
        }?.asString()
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

    private companion object {

        const val INCENTIVE = """{"baseRate":1.11,"premiumRate":2.22}"""
        const val SALARIED = """{"baseRate":1.11,"premiumRate":2.22,"lowTierCount":2,"lowTierRate":0.5,"premiumCountsTowardTier":false}"""
    }

    private fun call(
        method: String,
        path: String,
        login: Map<String, String>,
        body: String? = null,
    ): HttpResponse<String> {
        val publisher = body?.let { HttpRequest.BodyPublishers.ofString(it) } ?: HttpRequest.BodyPublishers.noBody()
        val request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:$port/api/v1/admin$path"))
            .header("Content-Type", "application/json")
            .method(method, publisher)
        login.forEach { (name, value) -> request.header(name, value) }

        return http.send(request.build(), HttpResponse.BodyHandlers.ofString())
    }
}
