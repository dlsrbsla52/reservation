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

/** 회원용 정류장 조회에서 pk·stopId·arsNo·stopName으로 찾을 때도 bookableOnly를 지키는지 실제 요청과 DB(H2)로 확인한다 */
@BusAppContextTest
@DisplayName("회원용 정류장 식별자 조회의 부킹 가능 조건")
class StopIdentifierBookableSpecTest {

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
    private val session by lazy {
        sessionRepository.logIn(MemberPrincipal(UUID.randomUUID(), MemberType.MEMBER, true, emptySet(), LoginSite.USER))
    }

    @BeforeEach
    fun setUp() = inTransaction {
        createAdminTestTables()
        clearGradeTables()
    }

    @Test
    fun `pk로 찾으면 bookableOnly가 true일 때 부킹할 수 있는 정류장만 나온다`() {
        val stops = saveFourKinds()

        stops.forEach { (kind, saved) ->
            val data = get("pk=${saved.pk}&bookableOnly=true")

            assertThat(names(data)).describedAs(kind).isEqualTo(expectedWhenBookableOnly(kind))
            assertThat(data.path("totalCnt").asLong()).describedAs(kind).isEqualTo(expectedWhenBookableOnly(kind).size.toLong())
        }
    }

    @Test
    fun `stopId로 찾으면 bookableOnly가 true일 때 부킹할 수 있는 정류장만 나온다`() {
        val stops = saveFourKinds()

        stops.forEach { (kind, saved) ->
            val data = get("stopId=${saved.stop.stopId}&bookableOnly=true")

            assertThat(names(data)).describedAs(kind).isEqualTo(expectedWhenBookableOnly(kind))
            assertThat(data.path("totalCnt").asLong()).describedAs(kind).isEqualTo(expectedWhenBookableOnly(kind).size.toLong())
        }
    }

    @Test
    fun `같은 arsNo를 쓰는 정류장들을 arsNo로 찾으면 bookableOnly가 true일 때 부킹할 수 있는 정류장만 나온다`() {
        val arsNo = saveFourKinds(sharedArsNo = true).values.first().stop.arsNo

        val data = get("arsNo=$arsNo&bookableOnly=true")

        assertThat(names(data)).containsExactly(nameOf(GRADED))
        assertThat(data.path("totalCnt").asLong()).isEqualTo(1)
    }

    @Test
    fun `stopName으로 찾으면 bookableOnly가 true일 때 부킹할 수 있는 정류장만 나온다`() {
        saveFourKinds()

        val data = get("stopName=${URLEncoder.encode(token, Charsets.UTF_8)}&bookableOnly=true")

        assertThat(names(data)).containsExactly(nameOf(GRADED))
        assertThat(data.path("totalCnt").asLong()).isEqualTo(1)
    }

    @Test
    fun `식별자로 찾을 때 bookableOnly를 빼거나 false로 주면 지금처럼 등급과 상관없이 나온다`() {
        val stops = saveFourKinds(sharedArsNo = true)
        val arsNo = stops.values.first().stop.arsNo

        listOf("", "&bookableOnly=false").forEach { condition ->
            stops.forEach { (kind, saved) ->
                assertThat(names(get("pk=${saved.pk}$condition"))).describedAs(kind).containsExactly(nameOf(kind))
                assertThat(names(get("stopId=${saved.stop.stopId}$condition"))).describedAs(kind).containsExactly(nameOf(kind))
            }
            assertThat(names(get("arsNo=$arsNo$condition")).filter { it.startsWith(token) })
                .containsExactlyInAnyOrderElementsOf(KINDS.map(::nameOf))
            assertThat(names(get("stopName=${URLEncoder.encode(token, Charsets.UTF_8)}$condition")))
                .containsExactlyInAnyOrderElementsOf(KINDS.map(::nameOf))
        }
    }

    /** 등급이 있는 곳, 등급이 없는 곳, 관리를 멈춘 곳, 관리 대상이 아닌 곳을 하나씩 만든다. sharedArsNo면 넷이 같은 arsNo를 쓴다 */
    private fun saveFourKinds(sharedArsNo: Boolean = false): Map<String, SavedStop> {
        val stops = KINDS.map { newTestStop(nameOf(it)) }.let { made ->
            if (sharedArsNo) made.map { it.copy(arsNo = made.first().arsNo) } else made
        }
        val (graded, ungraded, stopped, unmanaged) = stops
        var saved: Map<String, SavedStop> = emptyMap()
        inTransaction {
            saved = mapOf(
                GRADED to SavedStop(graded, graded.save()),
                UNGRADED to SavedStop(ungraded, ungraded.save()),
                STOPPED to SavedStop(stopped, stopped.save()),
                UNMANAGED to SavedStop(unmanaged, unmanaged.save()),
            )
            saveManagedStop(saved.getValue(GRADED).pk)
            saveManagedStop(saved.getValue(UNGRADED).pk)
            saveManagedStop(saved.getValue(STOPPED).pk, ManagedStopStatus.INACTIVE)
            saveGradeTable(GradeTableStatus.CURRENT, graded to "SA", stopped to "SA")
        }

        return saved
    }

    private fun expectedWhenBookableOnly(kind: String): List<String> = if (kind == GRADED) listOf(nameOf(GRADED)) else emptyList()

    private fun nameOf(kind: String): String = "$token-$kind"

    private fun names(data: JsonNode): List<String> = data.path("items").let { items ->
        (0 until items.size()).map { items[it].path("stopName").asString() }
    }

    private fun get(query: String): JsonNode {
        val request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:$port/api/v1/stop?$query")).GET()
        session.forEach { (name, value) -> request.header(name, value) }
        val response = http.send(request.build(), HttpResponse.BodyHandlers.ofString())
        assertThat(response.statusCode()).describedAs(response.body()).isEqualTo(200)

        return jsonMapper.readTree(response.body()).path("data")
    }

    private fun inTransaction(block: () -> Unit) = TransactionTemplate(transactionManager).executeWithoutResult { block() }

    private data class SavedStop(
        val stop: TestStop,
        val pk: UUID,
    )

    private companion object {

        const val GRADED = "등급 있음"
        const val UNGRADED = "등급 없음"
        const val STOPPED = "관리 안 함"
        const val UNMANAGED = "관리 대상 아님"
        val KINDS = listOf(GRADED, UNGRADED, STOPPED, UNMANAGED)
    }
}
