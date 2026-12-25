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
import com.media.bus.reservation.contract.entity.ContractEntity
import com.media.bus.reservation.contract.entity.ContractTable
import com.media.bus.stop.grade.entity.enums.GradeTableStatus
import org.assertj.core.api.Assertions.assertThat
import org.jetbrains.exposed.v1.core.eq
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.beans.factory.annotation.Value
import org.springframework.session.FindByIndexNameSessionRepository
import org.springframework.session.MapSession
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate
import tools.jackson.databind.json.JsonMapper
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.LocalDate
import java.time.ZoneId
import java.util.*

/** 종료일이 지난 줄이 같은 정류장의 유효한 줄을 중복으로 밀어내지 않는지 실제 요청과 DB(H2)로 확인한다 */
@BusAppContextTest
@DisplayName("기존 판매분의 종료일이 지난 줄")
class ExistingSaleEndedRowSpecTest {

    @Autowired
    private lateinit var sessionRepository: FindByIndexNameSessionRepository<MapSession>

    @Autowired
    private lateinit var transactionManager: PlatformTransactionManager

    @Autowired
    private lateinit var jsonMapper: JsonMapper

    @Value("\${local.server.port}")
    private var port: Int = 0

    private val http = HttpClient.newHttpClient()
    private val master by lazy {
        val permissions = setOf(Permission.READ, Permission.WRITE, Permission.MANAGE)
        sessionRepository.logIn(MemberPrincipal(UUID.randomUUID(), MemberType.ADMIN_MASTER, true, permissions, LoginSite.ADMIN))
    }
    private val today = LocalDate.now(ZoneId.of("Asia/Seoul"))
    private val yesterday = today.minusDays(1)
    private val nextMonth = today.plusDays(30)

    private lateinit var stop: TestStop
    private lateinit var stopPk: UUID

    @BeforeEach
    fun setUp() {
        inTransaction {
            createAdminTestTables()
            clearGradeTables()
            stop = newTestStop("종료 줄 ${UUID.randomUUID().toString().take(8)}")
            stopPk = stop.save()
            saveManagedStop(stopPk)
            saveGradeTable(GradeTableStatus.CURRENT, stop to "A")
        }
    }

    @Test
    fun `지난 줄이 먼저 오면 지난 줄은 ENDED이고 뒤의 유효한 줄이 들어간다`() {
        assertOutcomes(
            endDates = listOf(yesterday, nextMonth),
            previewed = listOf("ENDED", "READY"),
            imported = listOf("ENDED", "CREATED"),
        )
    }

    @Test
    fun `지난 줄이 나중에 와도 지난 줄은 ENDED이고 앞의 유효한 줄이 들어간다`() {
        assertOutcomes(
            endDates = listOf(nextMonth, yesterday),
            previewed = listOf("READY", "ENDED"),
            imported = listOf("CREATED", "ENDED"),
        )
    }

    @Test
    fun `종료일이 오늘인 줄은 유효해서 지난 줄 뒤에 와도 들어간다`() {
        assertOutcomes(
            endDates = listOf(yesterday, today),
            previewed = listOf("ENDED", "READY"),
            imported = listOf("ENDED", "CREATED"),
        )
    }

    @Test
    fun `종료일이 오늘인 줄도 유효한 줄이라 뒤의 유효한 줄은 DUPLICATED다`() {
        assertOutcomes(
            endDates = listOf(today, nextMonth),
            previewed = listOf("READY", "DUPLICATED"),
            imported = listOf("CREATED", "DUPLICATED"),
        )
    }

    @Test
    fun `지난 줄이 두 유효한 줄 사이에 끼어도 뒤의 유효한 줄은 DUPLICATED다`() {
        assertOutcomes(
            endDates = listOf(nextMonth, yesterday, nextMonth),
            previewed = listOf("READY", "ENDED", "DUPLICATED"),
            imported = listOf("CREATED", "ENDED", "DUPLICATED"),
        )
    }

    /** 같은 정류장의 줄들을 미리 보고 넣어 줄마다의 판정과 건수를 확인하고, 계약이 한 건만 생겼는지 확인한다 */
    private fun assertOutcomes(
        endDates: List<LocalDate>,
        previewed: List<String>,
        imported: List<String>,
    ) {
        val rows = endDates.map { mapOf("arsNo" to stop.arsNo, "stopName" to stop.name, "endDate" to it.toString()) }

        val preview = send("/contract/existing-sales/preview", rows)
        assertThat(preview.outcomes).containsExactlyElementsOf(previewed)
        assertThat(preview.readyCount).isEqualTo(1)
        assertThat(contractCount()).isZero()

        val import = send("/contract/existing-sales", rows)
        assertThat(import.outcomes).containsExactlyElementsOf(imported)
        assertThat(import.createdCount).isEqualTo(1)
        assertThat(contractCount()).isEqualTo(1)
    }

    private fun contractCount(): Int = inTransaction { ContractEntity.find { ContractTable.stopId eq stopPk }.toList().size }

    private fun send(path: String, rows: List<Map<String, String?>>): SaleResponse {
        val request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:$port/api/v1/admin$path"))
            .header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(jsonMapper.writeValueAsString(mapOf("rows" to rows))))
        master.forEach { (name, value) -> request.header(name, value) }
        val response = http.send(request.build(), HttpResponse.BodyHandlers.ofString())
        assertThat(response.statusCode()).describedAs(response.body()).isBetween(200, 299)
        val data = jsonMapper.readTree(response.body()).path("data")
        val results = data.path("results")

        return SaleResponse(
            readyCount = data.path("readyCount").asInt(-1),
            createdCount = data.path("createdCount").asInt(-1),
            outcomes = (0 until results.size()).map { results.get(it).path("outcome").asString() },
        )
    }

    private fun <T : Any> inTransaction(block: () -> T): T = TransactionTemplate(transactionManager).execute { block() }

    private data class SaleResponse(
        val readyCount: Int,
        val createdCount: Int,
        val outcomes: List<String>,
    )
}
