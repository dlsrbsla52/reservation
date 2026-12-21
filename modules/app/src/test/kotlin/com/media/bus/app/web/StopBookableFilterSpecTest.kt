package com.media.bus.app.web

import com.media.bus.app.support.TestStop
import com.media.bus.app.support.clearGradeTables
import com.media.bus.app.support.createAdminTestTables
import com.media.bus.app.support.newTestStop
import com.media.bus.app.support.save
import com.media.bus.app.support.saveGradeTable
import com.media.bus.app.support.saveManagedStop
import com.media.bus.contract.entity.member.MemberType
import com.media.bus.contract.security.LoginSite
import com.media.bus.contract.security.MemberPrincipal
import com.media.bus.stop.entity.enums.StopType
import com.media.bus.stop.grade.entity.enums.GradeTableStatus
import com.media.bus.stop.grade.entity.enums.ManagedStopStatus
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
import java.net.URLEncoder
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.util.*
import kotlin.random.Random

/** 회원용 정류장 목록과 지도의 bookableOnly 조건을 실제 요청과 DB(H2)로 확인한다 */
@BusAppContextTest
@DisplayName("회원용 정류장 조회의 부킹 가능 조건")
class StopBookableFilterSpecTest {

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
    private val latitude = "%.4f".format(Random.nextDouble(-60.0, -10.0))
    private val longitude = "%.4f".format(Random.nextDouble(-170.0, -10.0))
    private val session by lazy {
        sessionRepository.logIn(MemberPrincipal(UUID.randomUUID(), MemberType.MEMBER, true, emptySet(), LoginSite.USER))
    }

    @BeforeEach
    fun setUp() = inTransaction {
        createAdminTestTables()
        clearGradeTables()
    }

    @Test
    fun `목록은 bookableOnly가 true면 관리 중이고 현재 등급이 있는 정류장만 준다`() {
        saveFourKinds()

        val data = list("&bookableOnly=true")

        assertThat(names(data)).containsExactly("$token-등급 있음")
        assertThat(data.path("totalCnt").asLong()).isEqualTo(1)
    }

    @Test
    fun `목록은 bookableOnly를 빼거나 false로 주면 등급과 상관없이 모두 준다`() {
        saveFourKinds()

        listOf("", "&bookableOnly=false").forEach { condition ->
            val data = list(condition)

            assertThat(names(data)).containsExactly("$token-관리 대상 아님", "$token-관리 안 함", "$token-등급 없음", "$token-등급 있음")
            assertThat(data.path("totalCnt").asLong()).isEqualTo(4)
        }
    }

    @Test
    fun `목록의 쪽 나누기와 전체 수는 부킹할 수 있는 정류장만으로 센다`() {
        val bookable = listOf("나", "라").map { newTestStop("$token-$it") }
        inTransaction {
            listOf("가", "다").forEach { newTestStop("$token-$it").save() }
            bookable.forEach { saveManagedStop(it.save()) }
            saveGradeTable(GradeTableStatus.CURRENT, bookable[0] to "SSA", bookable[1] to "B")
        }

        val pages = (0..1).map { list("&bookableOnly=true&size=1&page=$it") }

        assertThat(pages.map { names(it) }).containsExactly(listOf("$token-나"), listOf("$token-라"))
        assertThat(pages.map { it.path("totalCnt").asLong() }).containsOnly(2)
    }

    @Test
    fun `목록은 bookableOnly와 정류소 유형을 함께 적용한다`() {
        val village = newTestStop("$token-마을")
        val center = newTestStop("$token-중앙")
        inTransaction {
            saveManagedStop(village.save(type = StopType.VILLAGE_BUS))
            saveManagedStop(center.save(type = StopType.CENTER_LANE))
            newTestStop("$token-등급 없는 마을").save(type = StopType.VILLAGE_BUS)
            saveGradeTable(GradeTableStatus.CURRENT, village to "A", center to "A")
        }

        assertThat(names(list("&bookableOnly=true&stopsType=VILLAGE_BUS"))).containsExactly("$token-마을")
    }

    @Test
    fun `지도는 bookableOnly가 true면 부킹할 수 있는 정류장만 주고 상한도 그 수로 센다`() {
        saveFourKinds()

        val data = bounds("&bookableOnly=true")
        val limited = bounds("&bookableOnly=true&limit=1")

        assertThat(names(data)).containsExactly("$token-등급 있음")
        assertThat(names(limited)).containsExactly("$token-등급 있음")
        assertThat(limited.path("truncated").asBoolean()).isFalse()
    }

    @Test
    fun `지도는 bookableOnly를 빼거나 false로 주면 등급과 상관없이 모두 준다`() {
        saveFourKinds()

        listOf("", "&bookableOnly=false").forEach { condition ->
            assertThat(names(bounds(condition)))
                .containsExactlyInAnyOrder("$token-관리 대상 아님", "$token-관리 안 함", "$token-등급 없음", "$token-등급 있음")
        }
    }

    @Test
    fun `적용된 등급표가 없으면 목록과 지도 모두 부킹할 수 있는 정류장이 없다`() {
        val stop = newTestStop("$token-준비 중인 등급표에만 있음")
        inTransaction {
            saveManagedStop(stop.save(longitude, latitude))
            saveGradeTable(GradeTableStatus.DRAFT, stop to "SSA")
            saveGradeTable(GradeTableStatus.RETIRED, stop to "SSA")
        }

        assertThat(names(list(""))).hasSize(1)
        assertThat(names(list("&bookableOnly=true"))).isEmpty()
        assertThat(names(bounds("&bookableOnly=true"))).isEmpty()
    }

    /** 등급이 있는 곳, 등급이 없는 곳, 관리를 멈춘 곳, 관리 대상이 아닌 곳을 같은 자리에 하나씩 만든다 */
    private fun saveFourKinds() = inTransaction {
        val graded = newTestStop("$token-등급 있음")
        val ungraded = newTestStop("$token-등급 없음")
        val stopped = newTestStop("$token-관리 안 함")
        saveManagedStop(graded.saveHere())
        saveManagedStop(ungraded.saveHere())
        saveManagedStop(stopped.saveHere(), ManagedStopStatus.INACTIVE)
        newTestStop("$token-관리 대상 아님").saveHere()
        saveGradeTable(GradeTableStatus.CURRENT, graded to "SA", stopped to "SA")
    }

    private fun TestStop.saveHere(): UUID = save(longitude, latitude)

    private fun list(condition: String): JsonNode = get("/api/v1/stop?keyword=${URLEncoder.encode(token, Charsets.UTF_8)}$condition")

    private fun bounds(condition: String): JsonNode =
        get("/api/v1/stop/map/bounds?swLat=$latitude&swLng=$longitude&neLat=$latitude&neLng=$longitude$condition")

    private fun names(data: JsonNode): List<String> = data.path("items").let { items ->
        (0 until items.size()).map { items[it].path("stopName").asString() }
    }

    private fun get(path: String): JsonNode {
        val request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:$port$path")).GET()
        session.forEach { (name, value) -> request.header(name, value) }
        val response = http.send(request.build(), HttpResponse.BodyHandlers.ofString())
        assertThat(response.statusCode()).describedAs(response.body()).isEqualTo(200)

        return jsonMapper.readTree(response.body()).path("data")
    }

    private fun inTransaction(block: () -> Unit) = TransactionTemplate(transactionManager).executeWithoutResult { block() }
}
