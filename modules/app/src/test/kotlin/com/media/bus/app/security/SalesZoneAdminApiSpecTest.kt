package com.media.bus.app.security

import com.media.bus.app.support.createAdminTestTables
import com.media.bus.app.web.BusAppContextTest
import com.media.bus.app.web.logIn
import com.media.bus.app.web.seedTestRegions
import com.media.bus.contract.entity.member.MemberType
import com.media.bus.contract.entity.member.Permission
import com.media.bus.contract.security.LoginSite
import com.media.bus.contract.security.MemberPrincipal
import com.media.bus.iam.audit.entity.AuditLogTable
import com.media.bus.iam.sales.entity.SalesAgencyEntity
import com.media.bus.iam.sales.service.SalesCalendar
import com.media.bus.iam.sales.zone.entity.SalesZoneDistrictTable
import com.media.bus.iam.sales.zone.entity.SalesZoneTable
import org.assertj.core.api.Assertions.assertThat
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.deleteAll
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.junit.jupiter.api.AfterEach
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

/** 판매 구역 관리 API의 권한, 응답 칸, 오류 코드, 감사 기록을 실제 요청으로 확인한다 */
@BusAppContextTest
@DisplayName("판매 구역 관리 API")
class SalesZoneAdminApiSpecTest {

    @Autowired
    private lateinit var sessionRepository: FindByIndexNameSessionRepository<MapSession>

    @Autowired
    private lateinit var transactionManager: PlatformTransactionManager

    @Autowired
    private lateinit var jsonMapper: JsonMapper

    @Value("\${local.server.port}")
    private var port: Int = 0

    private val http = HttpClient.newHttpClient()
    private val adminId = UUID.randomUUID()
    private val today = LocalDate.now(SalesCalendar.ZONE)
    private val master by lazy { logIn(MemberType.ADMIN_MASTER) }

    @BeforeEach
    fun setUp() {
        inTransaction {
            createAdminTestTables()
            seedTestRegions()
        }
        clearZones()
    }

    @AfterEach
    fun clearZones() {
        inTransaction {
            SalesZoneDistrictTable.deleteAll()
            SalesZoneTable.deleteAll()
        }
    }

    @Test
    fun `일반 관리자와 관리 권한이 없는 최고 관리자는 모든 판매 구역 API가 403이다`() {
        val zone = data(call("POST", "", createBody("STAFF")))
        val zoneId = zone.path("id").asString()
        val districtId = data(call("POST", "/$zoneId/districts", districtsBody(today, "41110"))).path("districts")[0].path("id").asString()

        listOf(
            logIn(MemberType.ADMIN_USER),
            logIn(MemberType.ADMIN_MASTER, setOf(Permission.READ, Permission.WRITE)),
        ).forEach { login ->
            val statuses = listOf(
                call("GET", "", login = login),
                call("POST", "", createBody("STAFF"), login),
                call("PUT", "/$zoneId", """{"name":"바꾼 이름"}""", login),
                call("POST", "/$zoneId/districts", districtsBody(today, "11110"), login),
                call("DELETE", "/$zoneId/districts/$districtId?effectiveTo=$today", login = login),
            ).map { it.statusCode() }

            assertThat(statuses).containsExactly(403, 403, 403, 403, 403)
        }
        val zones = data(call("GET", "")).toList()
        assertThat(zones.map { it.path("name").asString() to regionCodes(it) }).containsExactly(zone.path("name").asString() to listOf("41110"))
    }

    @Test
    fun `개발 관리자는 판매 구역을 만들고 조회한다`() {
        val developer = logIn(MemberType.ADMIN_DEVELOPER)

        val created = data(call("POST", "", createBody("COMMON"), developer))

        assertThat(data(call("GET", "", login = developer)).toList()).containsExactly(created)
    }

    @Test
    fun `파트너 구역 응답은 계약의 칸 이름과 값 그대로다`() {
        val (agencyId, agencyName) = saveAgency()
        val name = "구역-${UUID.randomUUID().toString().take(8)}"

        val created = data(call("POST", "", """{"name":"$name","zoneType":"PARTNER","agencyId":"$agencyId"}"""))
        val zoneId = created.path("id").asString()
        val added = data(call("POST", "/$zoneId/districts", districtsBody(today, "41110")))
        val district = added.path("districts")[0]
        val ended = data(call("DELETE", "/$zoneId/districts/${district.path("id").asString()}?effectiveTo=${today.plusDays(30)}"))
        val renamed = data(call("PUT", "/$zoneId", """{"name":"$name-2"}"""))

        assertThat(created.propertyNames()).containsExactlyInAnyOrder("id", "name", "zoneType", "agencyId", "agencyName", "districts")
        assertThat(listOf("name", "zoneType", "agencyId", "agencyName").map { created.path(it).asString() })
            .containsExactly(name, "PARTNER", agencyId.toString(), agencyName)
        assertThat(created.path("districts").isArray to created.path("districts").size()).isEqualTo(true to 0)
        assertThat(added.path("districts").size()).isEqualTo(1)
        assertThat(district.propertyNames()).containsExactlyInAnyOrder("id", "regionCode", "regionName", "effectiveFrom")
        assertThat(listOf("regionCode", "regionName", "effectiveFrom").map { district.path(it).asString() })
            .containsExactly("41110", "수원시", today.toString())
        assertThat(ended.path("districts")[0].propertyNames())
            .containsExactlyInAnyOrder("id", "regionCode", "regionName", "effectiveFrom", "effectiveTo")
        assertThat(ended.path("districts")[0].path("effectiveTo").asString()).isEqualTo(today.plusDays(30).toString())
        assertThat(renamed.path("name").asString()).isEqualTo("$name-2")
        assertThat(data(call("GET", "")).toList()).containsExactly(renamed)
    }

    @Test
    fun `파트너가 아닌 구역 응답에는 회사 칸이 없다`() {
        listOf("STAFF", "COMMON").forEach { zoneType ->
            val created = data(call("POST", "", createBody(zoneType)))

            assertThat(created.propertyNames()).containsExactlyInAnyOrder("id", "name", "zoneType", "districts")
            assertThat(created.path("zoneType").asString()).isEqualTo(zoneType)
        }
    }

    @Test
    fun `조회 날짜를 정하면 그날 적용 중이거나 뒤에 시작하는 지역이 나오고 생략하면 오늘이 기준이다`() {
        val zoneId = data(call("POST", "", createBody("STAFF"))).path("id").asString()
        val past = today.minusDays(100)
        val ended = data(call("POST", "/$zoneId/districts", districtsBody(past, "41110"))).path("districts")[0].path("id").asString()
        call("POST", "/$zoneId/districts", districtsBody(past, "11110"))
        call("POST", "/$zoneId/districts", districtsBody(today.plusDays(100), "11140"))

        val afterEnd = data(call("DELETE", "/$zoneId/districts/$ended?effectiveTo=${today.minusDays(10)}"))

        assertThat(regionCodes(afterEnd)).containsExactlyInAnyOrder("11110", "11140")
        assertThat(regionCodes(data(call("GET", ""))[0])).containsExactlyInAnyOrder("11110", "11140")
        assertThat(regionCodes(data(call("GET", "?date=${today.minusDays(10)}"))[0])).containsExactlyInAnyOrder("41110", "11110", "11140")
        assertThat(regionCodes(data(call("GET", "?date=${today.minusDays(9)}"))[0])).containsExactlyInAnyOrder("11110", "11140")
    }

    @Test
    fun `마지막 적용일이 시작일보다 앞이면 배정이 응답과 조회에서 사라진다`() {
        val zoneId = data(call("POST", "", createBody("STAFF"))).path("id").asString()
        val start = today.plusDays(100)
        val districtId = data(call("POST", "/$zoneId/districts", districtsBody(start, "41110"))).path("districts")[0].path("id").asString()

        val removed = data(call("DELETE", "/$zoneId/districts/$districtId?effectiveTo=${start.minusDays(1)}"))

        assertThat(removed.path("districts").size()).isZero()
        assertThat(data(call("GET", "?date=${start.minusDays(1)}"))[0].path("districts").size()).isZero()
    }

    @Test
    fun `거절은 계약의 상태와 오류 코드로 돌려준다`() {
        val (agencyId, _) = saveAgency()
        val first = data(call("POST", "", """{"name":"첫 구역","zoneType":"STAFF"}""")).path("id").asString()
        val second = data(call("POST", "", """{"name":"둘째 구역","zoneType":"COMMON"}""")).path("id").asString()
        val unknown = UUID.randomUUID()
        data(call("POST", "/$first/districts", districtsBody(today, "41110")))

        assertRejected(400, "A0059", call("POST", "", """{"name":"새 구역","zoneType":"PARTNER"}"""))
        assertRejected(400, "A0059", call("POST", "", """{"name":"새 구역","zoneType":"COMMON","agencyId":"$agencyId"}"""))
        assertRejected(409, "A0061", call("POST", "", """{"name":"첫 구역","zoneType":"COMMON"}"""))
        assertRejected(409, "A0061", call("PUT", "/$second", """{"name":"첫 구역"}"""))
        assertRejected(404, "A0056", call("PUT", "/$unknown", """{"name":"새 이름"}"""))
        assertRejected(404, "A0056", call("POST", "/$unknown/districts", districtsBody(today, "11110")))
        assertRejected(404, "A0056", call("DELETE", "/$unknown/districts/$unknown?effectiveTo=$today"))
        assertRejected(404, "A0062", call("DELETE", "/$first/districts/$unknown?effectiveTo=$today"))
        assertRejected(400, "A0060", call("POST", "/$second/districts", districtsBody(today, "11990")))
        assertRejected(400, "A0060", call("POST", "/$second/districts", districtsBody(today, "11110", "11999")))
        assertRejected(409, "A0058", call("POST", "/$second/districts", districtsBody(today, "11110", "41")))
        assertThat(regionCodes(data(call("GET", "")).single { it.path("id").asString() == second })).isEmpty()
    }

    @Test
    fun `겹침 메시지에 겹치는 지역과 그 지역이 들어 있는 구역 이름이 나온다`() {
        val first = data(call("POST", "", """{"name":"먼저 넣은 구역","zoneType":"STAFF"}""")).path("id").asString()
        val second = data(call("POST", "", createBody("STAFF"))).path("id").asString()
        data(call("POST", "/$first/districts", districtsBody(today, "41110")))

        val response = call("POST", "/$second/districts", districtsBody(today, "41110"))

        assertRejected(409, "A0058", response)
        assertThat(jsonMapper.readTree(response.body()).path("message").asString())
            .contains("먼저 넣은 구역")
            .containsAnyOf("수원시", "41110")
    }

    @Test
    fun `만들기와 이름 바꾸기와 지역 넣기와 빼기가 감사 로그에 남고 거절된 요청은 남지 않는다`() {
        val name = "구역-${UUID.randomUUID().toString().take(8)}"
        val zoneId = data(call("POST", "", """{"name":"$name","zoneType":"STAFF"}""")).path("id").asString()
        data(call("PUT", "/$zoneId", """{"name":"$name-2"}"""))
        val added = data(call("POST", "/$zoneId/districts", districtsBody(today, "41110", "11110"))).path("districts")
        assertRejected(400, "A0060", call("POST", "/$zoneId/districts", districtsBody(today, "11990")))
        data(call("DELETE", "/$zoneId/districts/${added[0].path("id").asString()}?effectiveTo=$today"))
        data(call("DELETE", "/$zoneId/districts/${added[1].path("id").asString()}?effectiveTo=${today.minusDays(1)}"))

        val rows = inTransaction {
            AuditLogTable.selectAll().where { AuditLogTable.actorId eq adminId.toString() }.orderBy(AuditLogTable.id).map {
                Triple(it[AuditLogTable.action], it[AuditLogTable.targetType], it[AuditLogTable.targetId]) to it[AuditLogTable.detail]
            }
        }

        assertThat(rows.map { it.first }).containsExactly(
            Triple("SALES_ZONE_CREATE", "SALES_ZONE", zoneId),
            Triple("SALES_ZONE_CHANGE", "SALES_ZONE", zoneId),
            Triple("SALES_ZONE_DISTRICT_ADD", "SALES_ZONE", zoneId),
            Triple("SALES_ZONE_DISTRICT_END", "SALES_ZONE", zoneId),
            Triple("SALES_ZONE_DISTRICT_END", "SALES_ZONE", zoneId),
        )
        val renamed = jsonMapper.readTree(rows[1].second ?: "{}")
        assertThat(renamed.path("before").path("name").asString() to renamed.path("after").path("name").asString())
            .isEqualTo(name to "$name-2")
    }

    private fun createBody(zoneType: String) = """{"name":"구역-${UUID.randomUUID().toString().take(8)}","zoneType":"$zoneType"}"""

    private fun districtsBody(effectiveFrom: LocalDate, vararg regionCodes: String) =
        """{"regionCodes":[${regionCodes.joinToString { "\"$it\"" }}],"effectiveFrom":"$effectiveFrom"}"""

    private fun regionCodes(zone: JsonNode): List<String> = zone.path("districts").toList().map { it.path("regionCode").asString() }

    private fun saveAgency(): Pair<UUID, String> = inTransaction {
        val agency = SalesAgencyEntity.create("테스트파트너-${UUID.randomUUID().toString().take(8)}", adminId)
        agency.id.value to agency.name
    }

    private fun data(response: HttpResponse<String>): JsonNode {
        val body = jsonMapper.readTree(response.body())
        assertThat(response.statusCode()).describedAs(response.body()).isBetween(200, 299)
        assertThat(body.path("code").asString()).isEqualTo("00000")

        return body.path("data")
    }

    private fun assertRejected(
        status: Int,
        code: String,
        response: HttpResponse<String>,
    ) {
        val actual = jsonMapper.readTree(response.body()).path("code").asString()
        assertThat(response.statusCode() to actual).describedAs(response.body()).isEqualTo(status to code)
    }

    private fun logIn(
        type: MemberType,
        permissions: Set<Permission> = setOf(Permission.READ, Permission.WRITE, Permission.MANAGE),
    ): Map<String, String> = sessionRepository.logIn(MemberPrincipal(adminId, type, true, permissions, LoginSite.ADMIN))

    private fun <T : Any> inTransaction(block: () -> T): T = TransactionTemplate(transactionManager).execute { block() }

    private fun call(
        method: String,
        path: String,
        body: String? = null,
        login: Map<String, String> = master,
    ): HttpResponse<String> {
        val publisher = body?.let { HttpRequest.BodyPublishers.ofString(it) } ?: HttpRequest.BodyPublishers.noBody()
        val request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:$port/api/v1/admin/sales/zone$path"))
            .header("Content-Type", "application/json")
            .method(method, publisher)
        login.forEach { (name, value) -> request.header(name, value) }

        return http.send(request.build(), HttpResponse.BodyHandlers.ofString())
    }
}
