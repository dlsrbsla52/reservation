package com.media.bus.app.security

import com.media.bus.app.support.TestStop
import com.media.bus.app.support.clearGradeTables
import com.media.bus.app.support.createAdminTestTables
import com.media.bus.app.support.newTestStop
import com.media.bus.app.support.save
import com.media.bus.app.support.saveGradeTable
import com.media.bus.app.support.saveManagedStop
import com.media.bus.app.web.BusAppContextTest
import com.media.bus.app.web.logIn
import com.media.bus.contract.entity.member.MemberType
import com.media.bus.contract.entity.member.Permission
import com.media.bus.contract.security.LoginSite
import com.media.bus.contract.security.MemberPrincipal
import com.media.bus.stop.grade.entity.enums.GradeTableStatus
import org.assertj.core.api.Assertions.assertThat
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
import java.time.ZoneId
import java.util.*

/** 기존 판매분의 정류장 찾기(같은 코드, 중복, 등급표 밖 코드), 형식 판정, 이름 정리 규칙을 실제 요청과 DB(H2)로 확인한다 */
@BusAppContextTest
@DisplayName("기존 판매분 정류장 찾기와 이름 정리")
class ExistingSaleMatchingSpecTest {

    @Autowired
    private lateinit var sessionRepository: FindByIndexNameSessionRepository<MapSession>

    @Autowired
    private lateinit var transactionManager: PlatformTransactionManager

    @Autowired
    private lateinit var jsonMapper: JsonMapper

    @Value("\${local.server.port}")
    private var port: Int = 0

    private val http = HttpClient.newHttpClient()
    private val token = UUID.randomUUID().toString().take(8)
    private val master by lazy {
        val permissions = setOf(Permission.READ, Permission.WRITE, Permission.MANAGE)
        sessionRepository.logIn(MemberPrincipal(UUID.randomUUID(), MemberType.ADMIN_MASTER, true, permissions, LoginSite.ADMIN))
    }
    private val endDate = LocalDate.now(KST).plusDays(30)

    @BeforeEach
    fun setUp() {
        inTransaction {
            createAdminTestTables()
            clearGradeTables()
        }
    }

    @Test
    fun `같은 코드가 등록된 곳과 미등록인 곳에 걸리고 이름이 어느 쪽과도 맞지 않으면 confirmed를 켜도 AMBIGUOUS이고 넣지 않는다`() {
        val registered = register(newTestStop("$token-같은 코드 등록"))
        val missing = newTestStop("$token-같은 코드 미등록").copy(arsNo = registered.stop.arsNo)
        gradeTable(registered.stop, missing)
        val unknownName = "$token-모르는 이름"

        val outcomes = listOf(null, false, true).flatMap { confirmed ->
            val row = listOf(saleRow(registered.stop, name = unknownName, confirmed = confirmed))
            outcomes(preview(row)) + outcomes(import(row))
        }

        assertThat(outcomes).hasSize(6).containsOnly("AMBIGUOUS")
        assertThat(contracts(registered.pk)).isEmpty()
    }

    @Test
    fun `찾은 정류장이 같으면 4자리와 5자리 코드로 오거나 확인한 다른 이름으로 와도 뒤의 줄은 DUPLICATED다`() {
        val zeroLed = register(newTestStop("$token-앞자리 0").let { it.copy(arsNo = "0" + checkNotNull(it.arsNo).takeLast(4)) })
        val renamed = register(newTestStop("$token-이름 다름"))
        gradeTable(zeroLed.stop, renamed.stop)
        val fiveDigits = checkNotNull(zeroLed.stop.arsNo)
        val rows = listOf(
            saleRow(zeroLed.stop) + ("arsNo" to fiveDigits.drop(1)),
            saleRow(zeroLed.stop) + ("arsNo" to fiveDigits),
            saleRow(renamed.stop, name = "${renamed.stop.name} 다름", confirmed = true),
            saleRow(renamed.stop),
        )

        val previewed = data(preview(rows))
        val imported = data(import(rows))

        assertThat(previewed.path("results").nodes().map { it.text("outcome") }).containsExactly("READY", "DUPLICATED", "READY", "DUPLICATED")
        assertThat(previewed.path("readyCount").asInt(-1)).isEqualTo(2)
        assertThat(imported.path("results").nodes().map { it.text("outcome") })
            .containsExactly("CREATED", "DUPLICATED", "CREATED", "DUPLICATED")
        assertThat(listOf(zeroLed, renamed).map { contracts(it.pk).size }).containsExactly(1, 1)
    }

    @Test
    fun `DB에 있는 정류장이라도 현재 등급표에 없는 코드는 NOT_FOUND이고 넣지 않는다`() {
        val current = register(newTestStop("$token-현재 등급표"))
        val managedOnly = register(newTestStop("$token-관리 대상만"))
        val retiredOnly = register(newTestStop("$token-지난 등급표만"))
        inTransaction { saveGradeTable(GradeTableStatus.RETIRED, retiredOnly.stop to "A") }
        gradeTable(current.stop)
        val rows = listOf(saleRow(managedOnly.stop), saleRow(retiredOnly.stop), saleRow(current.stop))

        assertThat(outcomes(preview(rows))).containsExactly("NOT_FOUND", "NOT_FOUND", "READY")
        assertThat(outcomes(import(rows))).containsExactly("NOT_FOUND", "NOT_FOUND", "CREATED")
        assertThat(listOf(managedOnly, retiredOnly).map { contracts(it.pk).size }).containsExactly(0, 0)
    }

    @Test
    fun `빈 코드와 공백뿐인 코드, 빈 날짜, ISO가 아닌 형식의 없는 날짜는 INVALID이고 넣지 않는다`() {
        val stops = (1..5).map { register(newTestStop("$token-형식 $it")) }
        gradeTable(*stops.map { it.stop }.toTypedArray())
        val nextYear = endDate.year + 1
        val rows = listOf(
            saleRow(stops[0].stop) + ("arsNo" to ""),
            saleRow(stops[1].stop) + ("arsNo" to "   "),
            saleRow(stops[2].stop, endDate = ""),
            saleRow(stops[3].stop, endDate = "%04d.02.30".format(nextYear)),
            saleRow(stops[4].stop, endDate = "%02d.02.30".format(nextYear % 100)),
        )

        assertThat(outcomes(preview(rows))).hasSize(rows.size).containsOnly("INVALID")
        assertThat(outcomes(import(rows))).hasSize(rows.size).containsOnly("INVALID")
        assertThat(stops.map { contracts(it.pk).size }).containsOnly(0)
    }

    @Test
    fun `판매 목록 이름의 줄바꿈과 앞뒤 공백은 지우고 견주어 같은 정류장으로 넣는다`() {
        val stops = (1..5).map { register(newTestStop("$token-정리 대상 $it")) }
        gradeTable(*stops.map { it.stop }.toTypedArray())
        val names = listOf(
            "\n${stops[0].stop.name}",
            "${stops[1].stop.name}\r\n",
            " \u3000${stops[2].stop.name}\u00A0 ",
            stops[3].stop.name.replaceFirst("정리", "정\n리"),
            "\r\n ${stops[4].stop.name.replaceFirst("대상", "대\r\n상")} ",
        )
        val rows = stops.zip(names).map { (registered, name) -> saleRow(registered.stop, name = name) }

        val previewed = data(preview(rows)).path("results").nodes()
        val imported = data(import(rows)).path("results").nodes()

        assertThat(previewed.map { it.text("outcome") }).hasSize(5).containsOnly("READY")
        assertThat(previewed.map { it.text("standardStopId") }).containsExactlyElementsOf(stops.map { it.stop.stopId })
        assertThat(imported.map { it.text("outcome") }).hasSize(5).containsOnly("CREATED")
        assertThat(stops.map { contracts(it.pk).size }).containsOnly(1)
    }

    @Test
    fun `등급표 이름의 줄바꿈과 앞뒤 공백도 지우고 견준다`() {
        val stops = (1..3).map { register(newTestStop("$token-등급표 정리 $it")) }
        gradeTable(
            stops[0].stop.copy(name = "\n${stops[0].stop.name} \u3000"),
            stops[1].stop.copy(name = stops[1].stop.name.replaceFirst("정리", "정\r\n리")),
            stops[2].stop.copy(name = "\u00A0${stops[2].stop.name}\r"),
        )
        val rows = stops.map { saleRow(it.stop) }

        assertThat(outcomes(preview(rows))).containsExactly("READY", "READY", "READY")
        assertThat(outcomes(import(rows))).containsExactly("CREATED", "CREATED", "CREATED")
        assertThat(stops.map { contracts(it.pk).size }).containsOnly(1)
    }

    @Test
    fun `가운데 공백이 다르거나 줄바꿈 자리에 공백이 들어간 이름은 NAME_DIFFERENT다`() {
        val spaced = register(newTestStop("$token-가운데 공백"))
        val broken = register(newTestStop("$token-줄바꿈"))
        gradeTable(spaced.stop, broken.stop.copy(name = "$token-줄\n바꿈"))
        val rows = listOf(saleRow(spaced.stop, name = "$token-가운데  공백"), saleRow(broken.stop, name = "$token-줄 바꿈"))

        assertThat(outcomes(preview(rows))).containsExactly("NAME_DIFFERENT", "NAME_DIFFERENT")
        assertThat(outcomes(import(rows))).containsExactly("NAME_DIFFERENT", "NAME_DIFFERENT")
        assertThat(listOf(spaced, broken).map { contracts(it.pk).size }).containsOnly(0)
    }

    @Test
    fun `같은 코드의 두 곳은 양쪽을 정리한 이름으로 가려진다`() {
        val first = register(newTestStop("$token-같은 코드 가"))
        val second = register(newTestStop("$token-같은 코드 나").copy(arsNo = first.stop.arsNo))
        gradeTable(first.stop, second.stop.copy(name = "${second.stop.name}\n"))
        val rows = listOf(saleRow(second.stop, name = " ${second.stop.name} "))

        val results = data(import(rows)).path("results").nodes()

        assertThat(results.map { it.text("outcome") to it.text("standardStopId") }).containsExactly("CREATED" to second.stop.stopId)
        assertThat(listOf(first, second).map { contracts(it.pk).size }).containsExactly(0, 1)
    }

    private data class Registered(
        val stop: TestStop,
        val pk: UUID,
    )

    private fun register(stop: TestStop): Registered = inTransaction {
        val pk = stop.save()
        saveManagedStop(pk)
        Registered(stop, pk)
    }

    private fun gradeTable(vararg stops: TestStop) {
        inTransaction { saveGradeTable(GradeTableStatus.CURRENT, *stops.map { it to "A" }.toTypedArray()) }
    }

    private fun saleRow(
        stop: TestStop,
        endDate: String = this.endDate.toString(),
        name: String = stop.name,
        confirmed: Boolean? = null,
    ): Map<String, Any?> = mapOf("arsNo" to stop.arsNo, "stopName" to name, "endDate" to endDate) +
        listOfNotNull(confirmed?.let { "confirmed" to it })

    private fun contracts(stopPk: UUID): List<JsonNode> = data(call("GET", "/contract?stopId=$stopPk&size=100")).path("items").nodes()

    private fun preview(rows: List<Map<String, Any?>>): HttpResponse<String> = call(
        "POST",
        "/contract/existing-sales/preview",
        mapOf("rows" to rows),
    )

    private fun import(rows: List<Map<String, Any?>>): HttpResponse<String> = call("POST", "/contract/existing-sales", mapOf("rows" to rows))

    private fun outcomes(response: HttpResponse<String>): List<String> = data(response).path("results").nodes().map { it.text("outcome") }

    /** 성공 응답인지 확인하고 data를 돌려준다 */
    private fun data(response: HttpResponse<String>): JsonNode {
        assertThat(response.statusCode()).describedAs(response.body()).isBetween(200, 299)
        val body = jsonMapper.readTree(response.body())
        assertThat(body.text("code")).isEqualTo("00000")

        return body.path("data")
    }

    private fun JsonNode.nodes(): List<JsonNode> = (0 until size()).map { get(it) }

    private fun JsonNode.text(name: String): String = path(name).asString()

    private fun call(
        method: String,
        path: String,
        body: Any? = null,
    ): HttpResponse<String> {
        val publisher =
            body?.let { HttpRequest.BodyPublishers.ofString(jsonMapper.writeValueAsString(it)) } ?: HttpRequest.BodyPublishers.noBody()
        val request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:$port/api/v1/admin$path"))
            .header("Content-Type", "application/json")
            .method(method, publisher)
        master.forEach { (name, value) -> request.header(name, value) }

        return http.send(request.build(), HttpResponse.BodyHandlers.ofString())
    }

    private fun <T : Any> inTransaction(block: () -> T): T = TransactionTemplate(transactionManager).execute { block() }

    private companion object {

        val KST: ZoneId = ZoneId.of("Asia/Seoul")
    }
}
