package com.media.bus.app.security

import com.media.bus.app.support.createAdminTestTables
import com.media.bus.app.web.BusAppContextTest
import com.media.bus.app.web.logIn
import com.media.bus.contract.entity.member.MemberType
import com.media.bus.contract.entity.member.Permission
import com.media.bus.contract.security.LoginSite
import com.media.bus.contract.security.MemberPrincipal
import com.media.bus.iam.audit.entity.AuditLogTable
import com.media.bus.stop.grade.entity.GradePriceTable
import com.media.bus.stop.grade.entity.enums.SalesGrade
import org.assertj.core.api.Assertions.assertThat
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.deleteAll
import org.jetbrains.exposed.v1.jdbc.insertAndGetId
import org.jetbrains.exposed.v1.jdbc.selectAll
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

/** 등급별 단가 관리 API의 권한·응답 칸·오류 코드·감사 기록을 실제 요청과 DB(H2)로 확인한다. 오늘은 한국 날짜이고 금액은 지어낸 값이다 */
@BusAppContextTest
@DisplayName("등급별 단가 관리 API")
class StopGradePriceAdminApiSpecTest {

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
    private val today = LocalDate.now(ZoneId.of("Asia/Seoul"))
    private val master by lazy { logIn(MemberType.ADMIN_MASTER) }

    @BeforeEach
    fun setUp() {
        inTransaction {
            createAdminTestTables()
            GradePriceTable.deleteAll()
        }
    }

    @Test
    fun `일반 관리자와 관리 권한이 없는 개발 관리자와 파트너와 회원은 모든 API에서 403이고 아무것도 바뀌지 않는다`() {
        val saved = savePrice(SalesGrade.A, today.plusDays(10), "800000")
        val requests = listOf(
            Triple("GET", "", null),
            Triple("POST", "", body("SA", today.plusDays(10), 1_500_000)),
            Triple("DELETE", "/$saved", null),
        )
        val denied = listOf(
            logIn(MemberType.ADMIN_USER),
            logIn(MemberType.ADMIN_DEVELOPER, setOf(Permission.READ, Permission.WRITE)),
            logIn(MemberType.PARTNER),
            sessionRepository.logIn(MemberPrincipal(adminId, MemberType.MEMBER, true, emptySet(), LoginSite.USER)),
        )

        val statuses = denied.flatMap { login -> requests.map { (method, path, body) -> call(method, path, body, login).statusCode() } }

        assertThat(statuses).hasSize(denied.size * requests.size).containsOnly(403)
        assertThat(savedIds()).containsExactly(saved)
        assertThat(auditActions()).isEmpty()
    }

    @Test
    fun `마스터가 등록하면 계약의 칸을 주고 개발 관리자도 목록을 보고 지울 수 있다`() {
        val created = data(call("POST", "", body("SSA", today.plusDays(10), 1_234_000)))

        assertThat(created.names()).containsExactlyInAnyOrder("id", "grade", "effectiveFrom", "monthlyPrice", "state", "createdBy", "createdAt")
        assertThat(listOf("grade", "effectiveFrom", "state", "createdBy").map { created.text(it) })
            .containsExactly("SSA", today.plusDays(10).toString(), "SCHEDULED", adminId.toString())
        assertThat(created.path("monthlyPrice").decimalValue()).isEqualByComparingTo("1234000")
        val developer = logIn(MemberType.ADMIN_DEVELOPER)
        assertThat(data(call("GET", "", login = developer)).nodes().map { it.text("id") }).containsExactly(created.text("id"))

        val deleted = call("DELETE", "/${created.text("id")}", login = developer)

        data(deleted)
        assertThat(jsonMapper.readTree(deleted.body()).names()).doesNotContain("data")
        assertThat(savedIds()).isEmpty()
    }

    @Test
    fun `오늘 시작하는 단가는 등록되고 적용 중이다`() {
        val created = data(call("POST", "", body("B", today, 1)))

        assertThat(listOf("effectiveFrom", "state").map { created.text(it) }).containsExactly(today.toString(), "CURRENT")
        assertThat(savedIds()).containsExactly(UUID.fromString(created.text("id")))
    }

    @Test
    fun `목록은 등급마다 적용 중인 것 하나와 적용 예정과 지난 단가를 상태로 나눠 준다`() {
        val saOld = savePrice(SalesGrade.SA, today.minusDays(30), "1400000")
        val saCurrent = savePrice(SalesGrade.SA, today.minusDays(1), "1500000")
        val saNext = savePrice(SalesGrade.SA, today.plusDays(5), "1600000")
        val bToday = savePrice(SalesGrade.B, today, "500000")
        val aNext = savePrice(SalesGrade.A, today.plusDays(1), "800000")

        val found = data(call("GET", "")).nodes().associateBy { it.text("id") }

        assertThat(found.mapValues { (_, node) -> node.text("grade") to node.text("state") }).containsExactlyInAnyOrderEntriesOf(
            mapOf(
                saOld.toString() to ("SA" to "SUPERSEDED"),
                saCurrent.toString() to ("SA" to "CURRENT"),
                saNext.toString() to ("SA" to "SCHEDULED"),
                bToday.toString() to ("B" to "CURRENT"),
                aNext.toString() to ("A" to "SCHEDULED"),
            ),
        )
        assertThat(found.getValue(saCurrent.toString()).text("effectiveFrom")).isEqualTo(today.minusDays(1).toString())
        assertThat(found.getValue(saCurrent.toString()).path("monthlyPrice").decimalValue()).isEqualByComparingTo("1500000")
    }

    @Test
    fun `어제 시작일과 0원과 음수와 소수점 아래가 있는 금액은 400 00260이고 저장하지 않는다`() {
        val invalid = listOf(
            body("A", today.minusDays(1), 800_000),
            body("A", today.plusDays(10), 0),
            body("A", today.plusDays(11), -800_000),
            body("A", today.plusDays(12), BigDecimal("800000.5")),
        )

        assertThat(invalid.map { error(call("POST", "", it)) }).hasSize(invalid.size).containsOnly(400 to "00260")
        assertThat(savedIds()).isEmpty()
        assertThat(auditActions()).isEmpty()
    }

    @Test
    fun `같은 등급과 시작일은 409 S0028이고 처음 값이 남는다`() {
        val first = data(call("POST", "", body("SA", today.plusDays(10), 1_500_000)))

        assertThat(error(call("POST", "", body("SA", today.plusDays(10), 1_600_000)))).isEqualTo(409 to "S0028")
        assertThat(savedIds()).containsExactly(UUID.fromString(first.text("id")))
    }

    @Test
    fun `오늘이나 앞날에 시작하는 단가는 지워지고 어제 이전에 시작한 것은 409 S0029, 없는 것은 404 S0030이다`() {
        val startsToday = savePrice(SalesGrade.A, today, "800000")
        val startsLater = savePrice(SalesGrade.A, today.plusDays(3), "810000")
        val startedYesterday = savePrice(SalesGrade.B, today.minusDays(1), "500000")

        assertThat(listOf(startsToday, startsLater).map { call("DELETE", "/$it").statusCode() }).containsOnly(200)
        assertThat(error(call("DELETE", "/$startedYesterday"))).isEqualTo(409 to "S0029")
        assertThat(error(call("DELETE", "/${UUID.randomUUID()}"))).isEqualTo(404 to "S0030")
        assertThat(savedIds()).containsExactly(startedYesterday)
    }

    @Test
    fun `지운 뒤에는 같은 등급과 시작일로 다시 등록된다`() {
        val first = data(call("POST", "", body("SA", today, 1_500_000)))
        data(call("DELETE", "/${first.text("id")}"))

        val again = data(call("POST", "", body("SA", today, 1_600_000)))

        assertThat(again.path("monthlyPrice").decimalValue()).isEqualByComparingTo("1600000")
        assertThat(savedIds()).containsExactly(UUID.fromString(again.text("id")))
    }

    @Test
    fun `등록과 삭제는 감사 로그를 한 줄씩 남기고 목록 조회와 실패한 요청은 남기지 않는다`() {
        val created = data(call("POST", "", body("SSA", today.plusDays(10), 2_000_000))).text("id")
        val started = savePrice(SalesGrade.SSA, today.minusDays(1), "1900000")
        data(call("GET", ""))
        error(call("POST", "", body("SSA", today.plusDays(10), 2_100_000)))
        error(call("DELETE", "/$started"))
        error(call("DELETE", "/${UUID.randomUUID()}"))
        data(call("DELETE", "/$created"))

        val rows = auditRows()

        assertThat(rows.map { it.action }).containsExactly("STOP_GRADE_PRICE_CREATE", "STOP_GRADE_PRICE_DELETE")
        assertThat(rows.map { it.targetType to it.targetId }).containsOnly("STOP_GRADE_PRICE" to created)
    }

    private data class AuditRow(
        val action: String,
        val targetType: String?,
        val targetId: String?,
    )

    private fun auditRows(): List<AuditRow> = inTransaction {
        AuditLogTable.selectAll().where { AuditLogTable.actorId eq adminId.toString() }.orderBy(AuditLogTable.id).map {
            AuditRow(it[AuditLogTable.action], it[AuditLogTable.targetType], it[AuditLogTable.targetId])
        }
    }

    private fun auditActions(): List<String> = auditRows().map { it.action }

    /** API를 거치지 않고 단가를 저장한다. 지난 시작일을 만들 때 쓴다 */
    private fun savePrice(
        grade: SalesGrade,
        effectiveFrom: LocalDate,
        price: String,
    ): UUID = inTransaction {
        GradePriceTable.insertAndGetId {
            it[GradePriceTable.grade] = grade
            it[GradePriceTable.effectiveFrom] = effectiveFrom
            it[monthlyPrice] = BigDecimal(price)
            it[createdBy] = UUID.randomUUID()
        }.value
    }

    private fun savedIds(): List<UUID> = inTransaction { GradePriceTable.selectAll().map { it[GradePriceTable.id].value } }

    private fun body(
        grade: String,
        effectiveFrom: LocalDate,
        monthlyPrice: Number,
    ): Map<String, Any?> = mapOf("grade" to grade, "effectiveFrom" to effectiveFrom.toString(), "monthlyPrice" to monthlyPrice)

    /** 성공 응답인지 확인하고 data를 돌려준다 */
    private fun data(response: HttpResponse<String>): JsonNode {
        assertThat(response.statusCode()).describedAs(response.body()).isBetween(200, 299)
        val body = jsonMapper.readTree(response.body())
        assertThat(body.text("code")).isEqualTo("00000")

        return body.path("data")
    }

    private fun error(response: HttpResponse<String>): Pair<Int, String> =
        response.statusCode() to jsonMapper.readTree(response.body()).text("code")

    private fun JsonNode.nodes(): List<JsonNode> = (0 until size()).map { get(it) }

    private fun JsonNode.text(name: String): String = path(name).asString()

    private fun JsonNode.names(): Set<String> = propertyNames().toSet()

    private fun logIn(type: MemberType, permissions: Set<Permission> = setOf(Permission.READ, Permission.WRITE, Permission.MANAGE)) =
        sessionRepository.logIn(MemberPrincipal(adminId, type, true, permissions, LoginSite.ADMIN))

    private fun call(
        method: String,
        path: String,
        body: Any? = null,
        login: Map<String, String> = master,
    ): HttpResponse<String> {
        val publisher =
            body?.let { HttpRequest.BodyPublishers.ofString(jsonMapper.writeValueAsString(it)) } ?: HttpRequest.BodyPublishers.noBody()
        val request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:$port/api/v1/admin/stop/grade-prices$path"))
            .header("Content-Type", "application/json")
            .method(method, publisher)
        login.forEach { (name, value) -> request.header(name, value) }

        return http.send(request.build(), HttpResponse.BodyHandlers.ofString())
    }

    private fun <T : Any> inTransaction(block: () -> T): T = TransactionTemplate(transactionManager).execute { block() }
}
