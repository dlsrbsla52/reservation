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
import com.media.bus.iam.sales.service.SalesCalendar
import com.media.bus.iam.sales.zone.entity.SalesZoneDistrictTable
import com.media.bus.iam.sales.zone.entity.SalesZoneTable
import org.assertj.core.api.Assertions.assertThat
import org.jetbrains.exposed.v1.core.and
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

/** 구역 이름의 공백 정리와 중복 판정, 이름 바꾸기와 지역 빼기의 감사 내용을 실제 요청으로 확인한다 */
@BusAppContextTest
@DisplayName("판매 구역 이름 정리와 감사 내용")
class SalesZoneAuditSpecTest {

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
    private val login by lazy {
        val permissions = setOf(Permission.READ, Permission.WRITE, Permission.MANAGE)
        sessionRepository.logIn(MemberPrincipal(adminId, MemberType.ADMIN_MASTER, true, permissions, LoginSite.ADMIN))
    }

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
    fun `지역 빼기 감사에 이전 시작일이 있고 다시 빼면 이전 종료일도 있다`() {
        val zoneId = createZone("강남")
        val start = today.plusDays(10)
        val firstEnd = today.plusDays(40)
        val secondEnd = today.plusDays(60)
        val districtId = addDistrict(zoneId, start)

        data(endDistrict(zoneId, districtId, firstEnd))
        data(endDistrict(zoneId, districtId, secondEnd))

        val (first, second) = details(DISTRICT_END, zoneId)
        assertThat(first).contains(start.toString(), firstEnd.toString())
        assertThat(second).contains(start.toString(), firstEnd.toString(), secondEnd.toString())
    }

    @Test
    fun `지역 배정이 지워지는 빼기의 감사에도 이전 시작일과 종료일이 있다`() {
        val zoneId = createZone("강남")
        val start = today.plusDays(10)
        val previousEnd = today.plusDays(40)
        val beforeStart = today.plusDays(5)
        val districtId = addDistrict(zoneId, start)
        data(endDistrict(zoneId, districtId, previousEnd))

        data(endDistrict(zoneId, districtId, beforeStart))

        assertThat(inTransaction { SalesZoneDistrictTable.selectAll().count() }).isZero()
        val rows = details(DISTRICT_END, zoneId)
        assertThat(rows).hasSize(2)
        assertThat(rows.last()).contains(start.toString(), previousEnd.toString(), beforeStart.toString())
    }

    @Test
    fun `종료일이 없던 배정이 지워져도 감사에 이전 시작일이 있다`() {
        val zoneId = createZone("강남")
        val start = today.plusDays(10)
        val districtId = addDistrict(zoneId, start)

        data(endDistrict(zoneId, districtId, today.plusDays(5)))

        assertThat(inTransaction { SalesZoneDistrictTable.selectAll().count() }).isZero()
        assertThat(details(DISTRICT_END, zoneId).single()).contains(start.toString())
    }

    @Test
    fun `구역 이름은 만들 때와 바꿀 때 모두 앞뒤 공백을 빼고 저장한다`() {
        val created = data(call("POST", "", zoneBody("  강남 1구역 ")))
        val createdNames = zoneNames()

        val renamed = data(rename(created.path("id").asString(), " 강남 2구역  "))

        assertThat(created.path("name").asString()).isEqualTo("강남 1구역")
        assertThat(createdNames).containsExactly("강남 1구역")
        assertThat(renamed.path("name").asString()).isEqualTo("강남 2구역")
        assertThat(zoneNames()).containsExactly("강남 2구역")
    }

    @Test
    fun `앞뒤 공백만 다른 이름이 이미 있으면 만들기와 이름 바꾸기를 중복으로 거절한다`() {
        createZone("강남")
        val otherId = createZone("서초")

        val responses = listOf(
            call("POST", "", zoneBody("강남 ")),
            call("POST", "", zoneBody(" 강남")),
            rename(otherId, "강남 "),
            rename(otherId, " 강남"),
        )

        assertThat(responses.map { it.statusCode() to jsonMapper.readTree(it.body()).path("code").asString() }).containsOnly(409 to "A0061")
        assertThat(zoneNames()).containsExactlyInAnyOrder("강남", "서초")
        assertThat(details(ZONE_CHANGE, otherId)).isEmpty()
    }

    @Test
    fun `같은 이름이나 공백만 다른 이름으로 저장하면 성공하고 감사가 남지 않는다`() {
        val zoneId = createZone("강남")

        val responses = listOf("강남", "강남 ", "  강남").map { data(rename(zoneId, it)) }

        assertThat(responses.map { it.path("name").asString() }).containsOnly("강남")
        assertThat(zoneNames()).containsExactly("강남")
        assertThat(details(ZONE_CHANGE, zoneId)).isEmpty()
    }

    @Test
    fun `이름이 달라지면 감사에 이전 이름과 공백을 뺀 새 이름이 남는다`() {
        val zoneId = createZone("강남")

        data(rename(zoneId, " 서초 "))

        val detail = jsonMapper.readTree(details(ZONE_CHANGE, zoneId).single())
        assertThat(detail).isEqualTo(jsonMapper.readTree("""{"before":{"name":"강남"},"after":{"name":"서초"}}"""))
    }

    private fun createZone(name: String): String = data(call("POST", "", zoneBody(name))).path("id").asString()

    private fun zoneBody(name: String) = """{"name":"$name","zoneType":"STAFF"}"""

    private fun rename(zoneId: String, name: String): HttpResponse<String> = call("PUT", "/$zoneId", """{"name":"$name"}""")

    private fun addDistrict(zoneId: String, effectiveFrom: LocalDate): String {
        val body = """{"regionCodes":["41110"],"effectiveFrom":"$effectiveFrom"}"""

        return data(call("POST", "/$zoneId/districts", body)).path("districts")[0].path("id").asString()
    }

    private fun endDistrict(
        zoneId: String,
        districtId: String,
        effectiveTo: LocalDate,
    ): HttpResponse<String> = call("DELETE", "/$zoneId/districts/$districtId?effectiveTo=$effectiveTo")

    private fun zoneNames(): List<String> = inTransaction { SalesZoneTable.selectAll().map { it[SalesZoneTable.name] } }

    /** 이 테스트의 관리자가 구역에 남긴 감사 내용을 남긴 순서대로 돌려준다 */
    private fun details(action: String, zoneId: String): List<String> = inTransaction {
        AuditLogTable.selectAll()
            .where {
                (AuditLogTable.actorId eq adminId.toString()) and (AuditLogTable.action eq action) and (AuditLogTable.targetId eq zoneId)
            }
            .orderBy(AuditLogTable.id)
            .map { it[AuditLogTable.detail].orEmpty() }
    }

    private fun data(response: HttpResponse<String>): JsonNode {
        assertThat(response.statusCode()).describedAs(response.body()).isBetween(200, 299)

        return jsonMapper.readTree(response.body()).path("data")
    }

    private fun <T : Any> inTransaction(block: () -> T): T = TransactionTemplate(transactionManager).execute { block() }

    private fun call(
        method: String,
        path: String,
        body: String? = null,
    ): HttpResponse<String> {
        val publisher = body?.let { HttpRequest.BodyPublishers.ofString(it) } ?: HttpRequest.BodyPublishers.noBody()
        val request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:$port/api/v1/admin/sales/zone$path"))
            .header("Content-Type", "application/json")
            .method(method, publisher)
        login.forEach { (name, value) -> request.header(name, value) }

        return http.send(request.build(), HttpResponse.BodyHandlers.ofString())
    }

    private companion object {

        const val ZONE_CHANGE = "SALES_ZONE_CHANGE"
        const val DISTRICT_END = "SALES_ZONE_DISTRICT_END"
    }
}
