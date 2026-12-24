package com.media.bus.app.security

import com.media.bus.app.support.TestStop
import com.media.bus.app.support.clearGradeTables
import com.media.bus.app.support.createAdminTestTables
import com.media.bus.app.support.newTestStop
import com.media.bus.app.support.save
import com.media.bus.app.support.saveManagedStop
import com.media.bus.app.web.BusAppContextTest
import com.media.bus.app.web.logIn
import com.media.bus.app.web.seedTestRegions
import com.media.bus.contract.entity.member.MemberType
import com.media.bus.contract.entity.member.Permission
import com.media.bus.contract.security.LoginSite
import com.media.bus.contract.security.MemberPrincipal
import com.media.bus.iam.audit.entity.AuditLogTable
import com.media.bus.stop.entity.StopEntity
import com.media.bus.stop.entity.StopTable
import com.media.bus.stop.grade.entity.ManagedStopTable
import org.assertj.core.api.Assertions.assertThat
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.update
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
import java.util.*

/** 등급표와 관리 대상 정류장 관리 API의 권한·응답 칸·오류 코드·감사 기록을 실제 요청과 DB(H2)로 확인한다 */
@BusAppContextTest
@DisplayName("등급표와 관리 대상 정류장 관리 API")
class StopGradeAdminApiSpecTest {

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
    private val token = UUID.randomUUID().toString().take(8)
    private val master by lazy { logIn(MemberType.ADMIN_MASTER) }

    @BeforeEach
    fun setUp() {
        inTransaction {
            createAdminTestTables()
            seedTestRegions()
            clearGradeTables()
        }
    }

    @Test
    fun `일반 관리자와 관리 권한이 없는 관리자는 모든 API에서 403이다`() {
        val table = createTable(1)
        val requests = listOf(
            Triple("POST", "/route-file/stops", mapOf("rows" to listOf(fileRow(newTestStop("$token-1"))))),
            Triple("GET", "/grade-tables", null),
            Triple("POST", "/grade-tables", tableBody(1)),
            Triple("POST", "/grade-tables/$table/stops", mapOf("rows" to listOf(gradeRow(1, newTestStop("$token-2"))))),
            Triple("GET", "/grade-tables/$table/report", null),
            Triple("POST", "/grade-tables/$table/activate", null),
            Triple("DELETE", "/grade-tables/$table", null),
            Triple("GET", "/managed", null),
        )
        val denied = listOf(
            logIn(MemberType.ADMIN_USER),
            logIn(MemberType.ADMIN_DEVELOPER, setOf(Permission.READ, Permission.WRITE)),
        )

        denied.forEach { login ->
            assertThat(requests.associate { (method, path, body) -> "$method $path" to call(method, path, body, login).statusCode() }.values)
                .hasSize(requests.size).containsOnly(403)
        }
        assertThat(data(call("GET", "/grade-tables")).nodes().map { it.text("id") }).containsExactly(table)
    }

    @Test
    fun `개발 관리자도 등급표를 만들고 조회할 수 있다`() {
        val developer = logIn(MemberType.ADMIN_DEVELOPER)

        val created = data(call("POST", "/grade-tables", tableBody(1), developer))

        assertThat(data(call("GET", "/grade-tables", login = developer)).nodes().map { it.text("id") }).containsExactly(created.text("id"))
        assertThat(call("GET", "/managed", login = developer).statusCode()).isEqualTo(200)
    }

    @Test
    fun `노선정류소를 올리면 넣은 수와 있던 수와 거절한 줄의 이유 코드를 주고 좌표를 저장한다`() {
        val added = newTestStop("$token-새 정류장")
        val existing = newTestStop("$token-있던 정류장")
        val invalidCode = newTestStop("$token-코드 오류")
        inTransaction { existing.save() }
        val rows = listOf(
            fileRow(added) + mapOf("xCrd" to "127.1234567", "yCrd" to "37.7654321"),
            fileRow(existing),
            fileRow(invalidCode) + mapOf("arsNo" to "A1"),
            mapOf("arsNo" to "90001", "stopName" to "$token-ID 없음", "xCrd" to "127.0", "yCrd" to "37.5"),
        )

        val result = data(call("POST", "/route-file/stops", mapOf("rows" to rows)))

        assertThat(result.names()).containsExactlyInAnyOrder("insertedCount", "existingCount", "rejectedCount", "rejected")
        assertThat(listOf("insertedCount", "existingCount", "rejectedCount").map { result.path(it).asInt() }).containsExactly(1, 1, 2)
        val rejected = result.path("rejected").nodes().associateBy { it.text("reason") }
        assertThat(rejected.keys).containsExactlyInAnyOrder("INVALID_ARS_NO", "INVALID_STOP_ID")
        assertThat(rejected.getValue("INVALID_ARS_NO").text("stopId")).isEqualTo(invalidCode.stopId)
        assertThat(rejected.getValue("INVALID_STOP_ID").names()).containsExactly("reason")
        val saved = inTransaction { StopEntity.find { StopTable.stopId eq added.stopId }.single().let { it.xCrd to it.yCrd } }
        assertThat(saved.first).isEqualByComparingTo("127.1234567")
        assertThat(saved.second).isEqualByComparingTo("37.7654321")
    }

    @Test
    fun `등급표를 만들고 목록을 보면 계약의 칸이 나오고 없는 값은 빠지며 최신 것이 먼저다`() {
        val first = data(call("POST", "/grade-tables", mapOf("baseDate" to "2026-11-01", "declaredCount" to 1)))
        val second = data(call("POST", "/grade-tables", mapOf("baseDate" to "2026-12-01", "declaredCount" to 2, "memo" to "12월")))

        val required = listOf("id", "baseDate", "status", "declaredCount", "rowCount", "createdAt")
        assertThat(first.names()).containsExactlyInAnyOrderElementsOf(required)
        assertThat(second.names()).containsExactlyInAnyOrderElementsOf(required + "memo")
        assertThat(listOf("baseDate", "status", "declaredCount", "rowCount", "memo").map { second.text(it) })
            .containsExactly("2026-12-01", "DRAFT", "2", "0", "12월")
        assertThat(data(call("GET", "/grade-tables")).nodes().map { it.text("id") }).containsExactly(second.text("id"), first.text("id"))
    }

    @Test
    fun `줄을 올리고 보고서를 보고 적용하면 계약의 칸이 그대로 나온다`() {
        val matched = newTestStop("$token-맞음")
        val missing = newTestStop("$token-없음")
        val mismatched = newTestStop("$token-코드 다름")
        val renamed = newTestStop("$token-이름 다름")
        inTransaction {
            matched.save()
            mismatched.copy(arsNo = missing.arsNo).save()
            renamed.copy(name = "$token-DB 이름").save()
        }
        val table = createTable(4)

        val appended = data(append(table, gradeRow(1, matched, "SSA"), gradeRow(2, missing), gradeRow(3, mismatched), gradeRow(4, renamed)))
        assertThat(appended.names()).containsExactlyInAnyOrder("receivedCount", "rowCount")
        assertThat(listOf("receivedCount", "rowCount").map { appended.path(it).asInt() }).containsExactly(4, 4)

        val report = data(call("GET", "/grade-tables/$table/report"))
        assertThat(report.names()).containsExactlyInAnyOrder(
            "table", "countsByGrade", "blockingErrorCount", "blockingErrors", "missingCount", "missingStops",
            "codeMismatchCount", "codeMismatches", "nameDifferenceCount", "nameDifferences", "canActivate",
        )
        assertThat(report.path("table").text("id")).isEqualTo(table)
        assertThat(listOf("SSA", "SA", "A", "B").map { report.path("countsByGrade").path(it).asInt(-1) }).containsExactly(1, 0, 3, 0)
        assertThat(report.path("countsByGrade").names()).hasSize(4)
        assertThat(listOf("blockingErrorCount", "missingCount", "codeMismatchCount", "nameDifferenceCount").map { report.path(it).asInt(-1) })
            .containsExactly(0, 1, 1, 1)
        assertThat(report.path("canActivate").asBoolean()).isTrue()
        assertThat(report.path("missingStops").nodes().single().textByName())
            .isEqualTo(mapOf("stopId" to missing.stopId, "arsNo" to missing.arsNo, "stopName" to missing.name))
        assertThat(report.path("codeMismatches").nodes().single().textByName()).isEqualTo(
            mapOf(
                "stopId" to mismatched.stopId,
                "arsNo" to mismatched.arsNo,
                "stopName" to mismatched.name,
                "currentArsNo" to missing.arsNo,
                "currentStopName" to mismatched.name,
            ),
        )
        assertThat(report.path("nameDifferences").nodes().single().text("currentStopName")).isEqualTo("$token-DB 이름")

        val activated = data(activate(table))
        assertThat(activated.textByName()).isEqualTo(mapOf("registeredCount" to "2", "unregisteredCount" to "2"))
        val current = data(call("GET", "/grade-tables")).nodes().single()
        assertThat(current.text("status")).isEqualTo("CURRENT")
        assertThat(current.names()).contains("activatedAt")
    }

    @Test
    fun `막는 오류는 종류와 줄 값을 주고 표 전체의 오류에는 줄 값이 없으며 적용하면 409 S0025다`() {
        val table = createTable(3)
        val invalid = newTestStop("$token-ID 오류").copy(stopId = "123")
        append(table, gradeRow(1, newTestStop("$token-맞음")), gradeRow(2, invalid))

        val report = data(call("GET", "/grade-tables/$table/report"))

        assertThat(report.path("canActivate").asBoolean()).isFalse()
        assertThat(report.path("blockingErrorCount").asInt()).isEqualTo(2)
        val errors = report.path("blockingErrors").nodes().associateBy { it.text("type") }
        assertThat(errors.keys).containsExactlyInAnyOrder("ROW_COUNT_MISMATCH", "INVALID_STOP_ID")
        assertThat(errors.getValue("ROW_COUNT_MISMATCH").names()).containsExactlyInAnyOrder("type", "message")
        assertThat(errors.getValue("INVALID_STOP_ID").textByName() - "message").isEqualTo(
            mapOf("type" to "INVALID_STOP_ID", "lineNo" to "2", "stopId" to "123", "arsNo" to invalid.arsNo, "stopName" to invalid.name),
        )
        assertThat(errors.getValue("INVALID_STOP_ID").names()).contains("message")
        assertThat(error(activate(table))).isEqualTo(409 to "S0025")
    }

    @Test
    fun `준비 중인 등급표를 지우면 목록에서 사라지고 응답에 data가 없다`() {
        val table = createTable(1)

        val response = call("DELETE", "/grade-tables/$table")

        data(response)
        assertThat(jsonMapper.readTree(response.body()).names()).doesNotContain("data")
        assertThat(data(call("GET", "/grade-tables")).size()).isZero()
    }

    @Test
    fun `없는 등급표는 404 S0023이다`() {
        val missing = "/grade-tables/${UUID.randomUUID()}"

        assertThat(
            listOf(
                call("POST", "$missing/stops", mapOf("rows" to listOf(gradeRow(1, newTestStop("$token-1"))))),
                call("GET", "$missing/report"),
                call("POST", "$missing/activate"),
                call("DELETE", missing),
            ).map { error(it) },
        ).hasSize(4).containsOnly(404 to "S0023")
    }

    @Test
    fun `적용한 등급표에는 줄을 올리거나 지울 수 없고 지난 등급표는 다시 적용할 수 없다`() {
        val stop = newTestStop("$token-1")
        val retired = activatedTable(stop to "A")
        val current = activatedTable(stop to "B")

        assertThat(error(append(current, gradeRow(2, newTestStop("$token-2"))))).isEqualTo(409 to "S0024")
        assertThat(error(call("DELETE", "/grade-tables/$current"))).isEqualTo(409 to "S0024")
        assertThat(error(activate(retired))).isEqualTo(409 to "S0025")
        assertThat(data(activate(current)).names()).containsExactlyInAnyOrder("registeredCount", "unregisteredCount")
    }

    @Test
    fun `빈 줄 목록은 400 S0026이고 200자를 넘는 메모와 0줄 등급표는 400이다`() {
        val table = createTable(1)

        assertThat(error(call("POST", "/route-file/stops", mapOf("rows" to emptyList<Any>())))).isEqualTo(400 to "S0026")
        assertThat(error(append(table))).isEqualTo(400 to "S0026")
        assertThat(call("POST", "/grade-tables", tableBody(1) + mapOf("memo" to "가".repeat(201))).statusCode()).isEqualTo(400)
        assertThat(call("POST", "/grade-tables", tableBody(0)).statusCode()).isEqualTo(400)
        assertThat(data(call("POST", "/grade-tables", tableBody(1) + mapOf("memo" to "가".repeat(200)))).text("memo")).hasSize(200)
    }

    @Test
    fun `관리 대상 목록은 등급과 검색어로 걸러지고 등급과 지역이 없으면 그 칸이 빠진다`() {
        val stops = listOf("가", "나", "다").map { newTestStop("$token-$it") }
        val other = newTestStop("다른 정류장")
        val ids = inTransaction { (stops + other).map { it.save() } }
        activatedTable(stops[0] to "SSA", stops[1] to "B", other to "SSA")
        inTransaction {
            saveManagedStop(ids[2])
            ManagedStopTable.update({ ManagedStopTable.stopId eq ids[0] }) { it[regionCode] = "41110" }
        }

        val byKeyword = managed("keyword=$token")
        val byGrade = managed("grade=SSA")
        val both = managed("keyword=$token&grade=SSA")

        assertThat(byKeyword.keys).containsExactlyInAnyOrder(*stops.map { it.name }.toTypedArray())
        assertThat(byGrade.keys).containsExactlyInAnyOrder(stops[0].name, other.name)
        val graded = both.values.single()
        assertThat(graded.textByName() - "regionName").isEqualTo(
            mapOf(
                "stopId" to ids[0].toString(),
                "standardStopId" to stops[0].stopId,
                "arsNo" to stops[0].arsNo,
                "stopName" to stops[0].name,
                "grade" to "SSA",
                "status" to "ACTIVE",
            ),
        )
        assertThat(graded.text("regionName")).contains("수원시")
        assertThat(byKeyword.getValue(stops[2].name).names())
            .containsExactlyInAnyOrder("stopId", "standardStopId", "arsNo", "stopName", "status")
    }

    @Test
    fun `관리 대상 목록은 쪽과 크기를 지키고 기본은 첫 쪽 20건이며 범위 밖의 크기와 모르는 등급은 400이다`() {
        val stops = (1..3).map { newTestStop("$token-$it") }
        inTransaction { stops.forEach { saveManagedStop(it.save()) } }

        val first = data(call("GET", "/managed?keyword=$token&size=2"))
        val second = data(call("GET", "/managed?keyword=$token&size=2&page=1"))
        val default = data(call("GET", "/managed"))

        assertThat(first.names()).containsExactlyInAnyOrder("items", "totalCnt", "pageRows", "pageNum")
        assertThat(listOf(first, second).map { it.path("items").size() }).containsExactly(2, 1)
        assertThat(listOf(first, second).map { page -> listOf("totalCnt", "pageRows", "pageNum").map { page.path(it).asInt() } })
            .containsExactly(listOf(3, 2, 0), listOf(3, 2, 1))
        assertThat(listOf("pageRows", "pageNum").map { default.path(it).asInt() }).containsExactly(20, 0)
        assertThat(listOf("size=0", "size=101", "page=-1", "grade=SSS").map { call("GET", "/managed?$it").statusCode() }).containsOnly(400)
    }

    @Test
    fun `정류장 올리기와 등급표 만들기와 적용과 삭제는 건수만 감사 로그에 남기고 정류장과 등급은 남기지 않는다`() {
        val stops = (1..3).map { newTestStop("$token-정류장 $it") }
        data(call("POST", "/route-file/stops", mapOf("rows" to stops.map(::fileRow))))
        val table = createTable(3)
        data(append(table, *stops.mapIndexed { index, stop -> gradeRow(index + 1, stop, "SSA") }.toTypedArray()))
        data(activate(table))
        val draft = createTable(1)
        data(append(draft, gradeRow(1, stops[0], "SSA")))
        data(call("DELETE", "/grade-tables/$draft"))

        val rows = auditRows()

        assertThat(rows.map { it.action }).containsExactly(
            "STOP_ROUTE_FILE_IMPORT",
            "STOP_GRADE_TABLE_CREATE",
            "STOP_GRADE_ROWS_APPEND",
            "STOP_GRADE_TABLE_ACTIVATE",
            "STOP_GRADE_TABLE_CREATE",
            "STOP_GRADE_ROWS_APPEND",
            "STOP_GRADE_TABLE_DELETE",
        )
        assertThat(rows.drop(1).map { it.targetId }).containsExactly(table, table, table, draft, draft, draft)
        assertThat(rows.map { it.detail.leafTexts() }.zip(listOf("3", "3", "3", "3", "1", "1", "1")))
            .allMatch { (values, count) -> count in values }
        val details = rows.joinToString { it.detail.toString() }
        assertThat(details).doesNotContain(token, "SSA").doesNotContain(stops.flatMap { listOfNotNull(it.stopId, it.name) })
        assertThat(rows).noneMatch { it.detail.hasArray() }
    }

    private data class AuditRow(
        val action: String,
        val targetId: String?,
        val detail: JsonNode,
    )

    private fun auditRows(): List<AuditRow> = inTransaction {
        AuditLogTable.selectAll().where { AuditLogTable.actorId eq adminId.toString() }.orderBy(AuditLogTable.id).map {
            AuditRow(it[AuditLogTable.action], it[AuditLogTable.targetId], jsonMapper.readTree(it[AuditLogTable.detail] ?: "{}"))
        }
    }

    private fun createTable(declaredCount: Int): String = data(call("POST", "/grade-tables", tableBody(declaredCount))).text("id")

    private fun activatedTable(vararg grades: Pair<TestStop, String>): String {
        val table = createTable(grades.size)
        data(append(table, *grades.mapIndexed { index, (stop, grade) -> gradeRow(index + 1, stop, grade) }.toTypedArray()))
        data(activate(table))

        return table
    }

    private fun append(table: String, vararg rows: Map<String, Any?>): HttpResponse<String> =
        call("POST", "/grade-tables/$table/stops", mapOf("rows" to rows.toList()))

    private fun activate(table: String): HttpResponse<String> = call("POST", "/grade-tables/$table/activate")

    private fun managed(query: String): Map<String, JsonNode> =
        data(call("GET", "/managed?$query")).path("items").nodes().associateBy { it.text("stopName") }

    private fun tableBody(declaredCount: Int): Map<String, Any?> = mapOf("baseDate" to "2026-12-01", "declaredCount" to declaredCount)

    private fun fileRow(stop: TestStop): Map<String, Any?> =
        mapOf("stopId" to stop.stopId, "arsNo" to stop.arsNo, "stopName" to stop.name, "xCrd" to "127.0", "yCrd" to "37.5")

    private fun gradeRow(
        lineNo: Int,
        stop: TestStop,
        grade: String = "A",
    ): Map<String, Any?> = mapOf("lineNo" to lineNo, "stopId" to stop.stopId, "arsNo" to stop.arsNo, "stopName" to stop.name, "grade" to grade)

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

    private fun JsonNode.textByName(): Map<String, String?> = names().associateWith { text(it) }

    private fun JsonNode.childNodes(): List<JsonNode> = if (isArray) nodes() else names().map { get(it) }

    private fun JsonNode.leafTexts(): List<String> = if (isContainer) childNodes().flatMap { it.leafTexts() } else listOf(asString())

    private fun JsonNode.hasArray(): Boolean = isArray || childNodes().any { it.hasArray() }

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
        val request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:$port/api/v1/admin/stop$path"))
            .header("Content-Type", "application/json")
            .method(method, publisher)
        login.forEach { (name, value) -> request.header(name, value) }

        return http.send(request.build(), HttpResponse.BodyHandlers.ofString())
    }

    private fun <T : Any> inTransaction(block: () -> T): T = TransactionTemplate(transactionManager).execute { block() }
}
