package com.media.bus.app.security

import com.media.bus.app.support.BookingStop
import com.media.bus.app.support.createAdminTestTables
import com.media.bus.app.support.insertMemberReservation
import com.media.bus.app.web.BusAppContextTest
import com.media.bus.app.web.logIn
import com.media.bus.contract.entity.member.MemberType
import com.media.bus.contract.entity.member.Permission
import com.media.bus.contract.security.LoginSite
import com.media.bus.contract.security.MemberPrincipal
import com.media.bus.iam.admin.entity.CommissionRateHistoryTable
import com.media.bus.iam.admin.entity.ContractCommissionOverrideTable
import com.media.bus.iam.admin.entity.ManagerCommissionEntity
import com.media.bus.iam.admin.entity.ManagerCommissionTable
import org.assertj.core.api.Assertions.assertThat
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.SchemaUtils
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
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
import java.util.*

/** 정산 비율 요청의 상한과 관리자 계약·예약 검색 조건의 처리를 실제 요청으로 확인한다 */
@BusAppContextTest
@DisplayName("관리자 입력 규칙")
class AdminInputRuleSpecTest {

    @Autowired
    private lateinit var sessionRepository: FindByIndexNameSessionRepository<MapSession>

    @Autowired
    private lateinit var transactionManager: PlatformTransactionManager

    @Autowired
    private lateinit var jsonMapper: JsonMapper

    @Value("\${local.server.port}")
    private var port: Int = 0

    private val http = HttpClient.newHttpClient()
    private val login by lazy {
        val permissions = setOf(Permission.READ, Permission.WRITE, Permission.MANAGE)
        sessionRepository.logIn(MemberPrincipal(UUID.randomUUID(), MemberType.ADMIN_MASTER, true, permissions, LoginSite.ADMIN))
    }

    @BeforeEach
    fun createTables() {
        inTransaction {
            createAdminTestTables()
            SchemaUtils.create(ContractCommissionOverrideTable)
        }
    }

    @Nested
    @DisplayName("정산 비율")
    inner class CommissionRate {

        private val memberId = UUID.randomUUID()
        private val contractId = UUID.randomUUID()

        @BeforeEach
        fun saveCommission() {
            inTransaction { ManagerCommissionEntity.create(memberId, INITIAL_RATE) }
        }

        @Test
        fun `기본 정산 비율 수정은 사유 500자와 소수 두 자리를 받는다`() {
            val response = updateDefault("12.34", LONGEST_REASON)

            assertThat(response.statusCode()).describedAs(response.body()).isEqualTo(200)
            assertThat(defaultRate()).isEqualByComparingTo("12.34")
            assertThat(reasons()).containsExactly(LONGEST_REASON)
        }

        @Test
        fun `기본 정산 비율 수정은 사유가 501자이거나 소수가 세 자리면 400이고 비율과 이력이 그대로다`() {
            val responses = listOf(updateDefault("12.34", TOO_LONG_REASON), updateDefault("12.345", "더미 사유"))

            assertThat(responses.map { it.statusCode() }).containsExactly(400, 400)
            assertThat(defaultRate()).isEqualByComparingTo(INITIAL_RATE)
            assertThat(reasons()).isEmpty()
        }

        @Test
        fun `계약별 오버라이드는 사유 500자와 소수 두 자리를 받는다`() {
            val response = upsertOverride("12.34", LONGEST_REASON)

            assertThat(response.statusCode()).describedAs(response.body()).isEqualTo(200)
            assertThat(overrideRates().single()).isEqualByComparingTo("12.34")
            assertThat(reasons()).containsExactly(LONGEST_REASON)
        }

        @Test
        fun `계약별 오버라이드는 사유가 501자이거나 소수가 세 자리면 400이고 아무것도 저장하지 않는다`() {
            val responses = listOf(upsertOverride("12.34", TOO_LONG_REASON), upsertOverride("12.345", "더미 사유"))

            assertThat(responses.map { it.statusCode() }).containsExactly(400, 400)
            assertThat(overrideRates()).isEmpty()
            assertThat(reasons()).isEmpty()
        }

        private fun updateDefault(rate: String, reason: String) =
            call("PUT", "/commission/$memberId", """{"rate":$rate,"reason":"$reason"}""")

        private fun upsertOverride(rate: String, reason: String) =
            call("PUT", "/commission/contract/$contractId/override", """{"memberId":"$memberId","rate":$rate,"reason":"$reason"}""")

        private fun defaultRate(): BigDecimal = inTransaction {
            ManagerCommissionTable.selectAll()
                .where { ManagerCommissionTable.memberId eq memberId }
                .single()[ManagerCommissionTable.commissionRate]
        }

        private fun overrideRates(): List<BigDecimal> = inTransaction {
            ContractCommissionOverrideTable.selectAll()
                .where { ContractCommissionOverrideTable.contractId eq contractId }
                .map { it[ContractCommissionOverrideTable.commissionRate] }
        }

        private fun reasons(): List<String> = inTransaction {
            CommissionRateHistoryTable.selectAll()
                .where { CommissionRateHistoryTable.memberId eq memberId }
                .map { it[CommissionRateHistoryTable.reason].orEmpty() }
        }
    }

    @Nested
    @DisplayName("계약 검색")
    inner class ContractSearch {

        @Test
        fun `검색어는 100자까지 받고 101자면 400 C0005다`() {
            val longest = call("GET", "/contract?keyword=${"a".repeat(100)}")
            val tooLong = call("GET", "/contract?keyword=${"a".repeat(101)}")

            assertThat(longest.statusCode()).describedAs(longest.body()).isEqualTo(200)
            assertThat(tooLong.statusCode() to code(tooLong)).isEqualTo(400 to "C0005")
        }

        @Test
        fun `시작 범위는 앞뒤가 같으면 받고 뒤집히면 400 C0006이다`() {
            val same = call("GET", "/contract?contractStartFrom=$PAST&contractStartTo=$PAST")
            val reversed = call("GET", "/contract?contractStartFrom=$FUTURE&contractStartTo=$PAST")

            assertThat(same.statusCode()).describedAs(same.body()).isEqualTo(200)
            assertThat(reversed.statusCode() to code(reversed)).isEqualTo(400 to "C0006")
        }
    }

    @Nested
    @DisplayName("예약 검색")
    inner class ReservationSearch {

        private val stopId = UUID.randomUUID()
        private lateinit var reservationId: String

        @BeforeEach
        fun saveReservation() {
            reservationId = inTransaction { insertMemberReservation(BookingStop(stopId, "900000000", null, "테스트 정류장")) }.toString()
        }

        @Test
        fun `신청 기간이 빈 문자열이면 그 조건이 없는 것과 같다`() {
            assertThat(found("createdFrom=&createdTo=")).containsExactly(reservationId)
            assertThat(found("createdFrom=&createdTo=$FUTURE")).containsExactly(reservationId)
            assertThat(found("createdFrom=$PAST&createdTo=")).containsExactly(reservationId)
            assertThat(found("createdFrom=&createdTo=$PAST")).isEmpty()
            assertThat(found("createdFrom=$FUTURE&createdTo=")).isEmpty()
        }

        @ParameterizedTest
        @ValueSource(strings = ["createdFrom=abc", "createdTo=abc", "createdFrom=2026-13-01T00:00:00Z", "createdTo=2026-01-01"])
        fun `신청 기간의 형식이 틀리면 400 00260이다`(query: String) {
            val response = search(query)

            assertThat(response.statusCode() to code(response)).describedAs(response.body()).isEqualTo(400 to "00260")
        }

        @Test
        fun `음수 페이지는 첫 페이지로 고치고 크기는 1건에서 100건 사이로 맞춘다`() {
            val large = page("page=-1&size=100000")
            val small = page("page=0&size=0")

            assertThat(large.path("pageNum").asInt() to large.path("pageRows").asInt()).isEqualTo(0 to 100)
            assertThat(small.path("pageNum").asInt() to small.path("pageRows").asInt()).isEqualTo(0 to 1)
            assertThat(large.path("items").toList().map { it.path("reservationId").asString() }).containsExactly(reservationId)
        }

        private fun found(query: String): List<String> = page(query).path("items").toList().map { it.path("reservationId").asString() }

        private fun page(query: String): JsonNode {
            val response = search(query)
            assertThat(response.statusCode()).describedAs(response.body()).isEqualTo(200)

            return jsonMapper.readTree(response.body()).path("data")
        }

        private fun search(query: String): HttpResponse<String> = call("GET", "/reservation/reservations?stopId=$stopId&$query")
    }

    private fun code(response: HttpResponse<String>): String = jsonMapper.readTree(response.body()).path("code").asString()

    private fun <T : Any> inTransaction(block: () -> T): T = TransactionTemplate(transactionManager).execute { block() }

    private fun call(
        method: String,
        path: String,
        body: String? = null,
    ): HttpResponse<String> {
        val publisher = body?.let { HttpRequest.BodyPublishers.ofString(it) } ?: HttpRequest.BodyPublishers.noBody()
        val request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:$port/api/v1/admin$path"))
            .header("Content-Type", "application/json")
            .method(method, publisher)
        login.forEach { (name, value) -> request.header(name, value) }

        return http.send(request.build(), HttpResponse.BodyHandlers.ofString())
    }

    private companion object {

        const val PAST = "2020-01-01T00:00:00Z"
        const val FUTURE = "2099-01-01T00:00:00Z"
        val INITIAL_RATE = BigDecimal("1.11")
        val LONGEST_REASON = "가".repeat(500)
        val TOO_LONG_REASON = "가".repeat(501)
    }
}
