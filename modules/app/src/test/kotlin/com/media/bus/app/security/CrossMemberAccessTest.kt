package com.media.bus.app.security

import com.media.bus.app.web.BusAppContextTest
import com.media.bus.app.web.RedisAuditMockTestConfig
import com.media.bus.app.web.logIn
import com.media.bus.contract.entity.member.MemberType
import com.media.bus.contract.security.LoginSite
import com.media.bus.contract.security.MemberPrincipal
import com.media.bus.reservation.contract.dto.request.CreateContractRequest
import com.media.bus.reservation.contract.entity.ContractEntity
import com.media.bus.reservation.contract.entity.ContractTable
import com.media.bus.reservation.contract.entity.enums.PaymentCycle
import com.media.bus.reservation.contract.entity.enums.PaymentMethod
import com.media.bus.reservation.reservation.dto.response.StopInfo
import com.media.bus.reservation.reservation.entity.ReservationConsultationTable
import com.media.bus.reservation.reservation.entity.ReservationEntity
import com.media.bus.reservation.reservation.entity.ReservationTable
import com.media.bus.reservation.reservation.entity.enums.ReservationStatus
import org.assertj.core.api.Assertions.assertThat
import org.jetbrains.exposed.v1.jdbc.SchemaUtils
import org.jetbrains.exposed.v1.jdbc.transactions.TransactionManager
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.beans.factory.annotation.Value
import org.springframework.context.annotation.Import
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
import java.time.OffsetDateTime
import java.util.*

/** 로그인한 회원이 다른 회원의 ID를 넣어 보내도 예약·계약·세션에 닿지 못하는지 실제 DB와 요청으로 확인한다 */
@BusAppContextTest
@Import(RedisAuditMockTestConfig::class)
@DisplayName("다른 회원의 정보 접근 차단")
class CrossMemberAccessTest {

    @Autowired
    private lateinit var sessionRepository: FindByIndexNameSessionRepository<MapSession>

    @Autowired
    private lateinit var transactionManager: PlatformTransactionManager

    @Autowired
    private lateinit var jsonMapper: JsonMapper

    @Value("\${local.server.port}")
    private var port: Int = 0

    private val http = HttpClient.newHttpClient()

    private val owner = Member()
    private val attacker = Member()

    @BeforeEach
    fun setUp() {
        inTransaction {
            TransactionManager.current().exec("CREATE SCHEMA IF NOT EXISTS reservation")
            SchemaUtils.create(ReservationTable, ReservationConsultationTable, ContractTable)
        }
    }

    @Test
    fun `남의 예약을 조회하면 403이다`() {
        val reservationId = saveReservation(owner)

        assertRejected(attacker.get("/api/v1/reservation/$reservationId"), 403, "R0002")

        assertThat(owner.get("/api/v1/reservation/$reservationId").statusCode()).isEqualTo(200)
    }

    @Test
    fun `남의 예약을 취소하면 404이고 예약은 그대로다`() {
        val reservationId = saveReservation(owner)

        assertRejected(attacker.delete("/api/v1/reservation/$reservationId"), 404, "R0001")
        assertThat(statusOf(reservationId)).isEqualTo(ReservationStatus.PENDING)

        assertThat(owner.delete("/api/v1/reservation/$reservationId").statusCode()).isEqualTo(200)
        assertThat(statusOf(reservationId)).isEqualTo(ReservationStatus.CANCELLED)
    }

    @Test
    fun `남의 계약을 조회하면 403이다`() {
        val contractId = saveContract(owner.id)

        assertRejected(attacker.get("/api/v1/contract/$contractId"), 403, "C0002")

        assertThat(owner.get("/api/v1/contract/$contractId").statusCode()).isEqualTo(200)
    }

    @Test
    fun `회원이 연결되지 않은 계약은 아무 회원도 조회할 수 없다`() {
        val contractId = saveContract(memberId = null)

        assertRejected(attacker.get("/api/v1/contract/$contractId"), 403, "C0002")
    }

    @Test
    fun `내 예약 목록에는 내 예약만 나온다`() {
        saveReservation(attacker)
        val mine = saveReservation(owner)

        assertOnlyMine(owner.get("/api/v1/reservation/me"), "reservationId", mine)
    }

    @Test
    fun `내 계약 목록에는 내 계약만 나온다`() {
        saveContract(attacker.id)
        saveContract(memberId = null)
        val mine = saveContract(owner.id)

        assertOnlyMine(owner.get("/api/v1/contract/me"), "id", mine)
    }

    @Test
    fun `남의 세션 ID를 보내도 그 회원은 로그인이 유지된다`() {
        val sessionId = dataOf(owner.get(SESSIONS)).single().path("sessionId").asString()

        attacker.delete("$SESSIONS/$sessionId")
        assertThat(owner.get(SESSIONS).statusCode()).isEqualTo(200)

        owner.delete("$SESSIONS/$sessionId")
        assertThat(owner.get(SESSIONS).statusCode()).isEqualTo(401)
    }

    /** 로그인해 둔 회원 */
    private inner class Member {

        val id: UUID = UUID.randomUUID()
        private val login by lazy {
            sessionRepository.logIn(MemberPrincipal(id, MemberType.MEMBER, true, emptySet(), LoginSite.USER))
        }

        fun get(path: String): HttpResponse<String> = send("GET", path)

        fun delete(path: String): HttpResponse<String> = send("DELETE", path)

        private fun send(method: String, path: String): HttpResponse<String> {
            val request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:$port$path"))
                .method(method, HttpRequest.BodyPublishers.noBody())
            login.forEach { (name, value) -> request.header(name, value) }

            return http.send(request.build(), HttpResponse.BodyHandlers.ofString())
        }
    }

    private fun assertRejected(
        response: HttpResponse<String>,
        status: Int,
        code: String,
    ) {
        assertThat(response.statusCode()).isEqualTo(status)
        assertThat(response.body()).contains("\"code\":\"$code\"").doesNotContain("\"data\"")
    }

    private fun assertOnlyMine(
        response: HttpResponse<String>,
        idField: String,
        id: UUID,
    ) {
        val page = dataOf(response)
        assertThat(page.path("items").toList().map { it.path(idField).asString() }).containsExactly(id.toString())
        assertThat(page.path("totalCnt").asLong()).isEqualTo(1)
    }

    private fun dataOf(response: HttpResponse<String>): JsonNode {
        assertThat(response.statusCode()).isEqualTo(200)

        return jsonMapper.readTree(response.body()).path("data")
    }

    private fun saveReservation(member: Member): UUID = inTransaction {
        ReservationEntity.create(
            memberId = member.id,
            stopId = UUID.randomUUID(),
            slotNo = 1,
            consultationRequestedAt = OffsetDateTime.now(),
            desiredContractStartDate = LocalDate.now().plusDays(30),
            holdExpiresAt = OffsetDateTime.now().plusDays(7),
        ).id.value
    }

    private fun saveContract(memberId: UUID?): UUID = inTransaction {
        val stop = StopInfo(id = UUID.randomUUID(), stopId = "12345", stopName = "테스트 정류소", arsNo = "01234", bookable = true)
        val start = OffsetDateTime.now()
        val request = CreateContractRequest(
            stopId = stop.id,
            contractName = "테스트 계약",
            totalAmount = 1000.toBigDecimal(),
            payAmount = null,
            paymentCycle = PaymentCycle.MONTHLY,
            paymentMethod = PaymentMethod.CARD,
            memberId = memberId,
            note = null,
            contractStartDate = start,
            contractEndDate = start.plusMonths(1),
        )
        ContractEntity.create(stop, request, slotNo = 1, endDate = start.plusMonths(1)).id.value
    }

    private fun statusOf(reservationId: UUID): ReservationStatus = inTransaction { ReservationEntity[reservationId].status }

    private fun <T : Any> inTransaction(block: () -> T): T = TransactionTemplate(transactionManager).execute { block() }

    private companion object {

        const val SESSIONS = "/api/v1/auth/sessions"
    }
}
