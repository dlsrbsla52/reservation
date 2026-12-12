package com.media.bus.app.security

import com.media.bus.app.web.BusAppContextTest
import com.media.bus.app.web.logIn
import com.media.bus.contract.entity.member.MemberType
import com.media.bus.contract.entity.member.Permission
import com.media.bus.contract.security.LoginSite
import com.media.bus.contract.security.MemberPrincipal
import com.media.bus.reservation.reservation.entity.ReservationConsultationEntity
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

/** 관리자의 상담 메모와 담당자가 회원에게는 나가지 않고 관리자에게는 보이는지 실제 응답으로 확인한다 */
@BusAppContextTest
@DisplayName("예약 상세의 상담 메모")
class ReservationDetailPrivacyTest {

    @Autowired
    private lateinit var sessionRepository: FindByIndexNameSessionRepository<MapSession>

    @Autowired
    private lateinit var transactionManager: PlatformTransactionManager

    @Autowired
    private lateinit var jsonMapper: JsonMapper

    @Value("\${local.server.port}")
    private var port: Int = 0

    private val member = MemberPrincipal(UUID.randomUUID(), MemberType.MEMBER, true, emptySet(), LoginSite.USER)
    private val admin = MemberPrincipal(
        UUID.randomUUID(),
        MemberType.ADMIN_MASTER,
        true,
        setOf(Permission.MANAGE),
        LoginSite.ADMIN,
    )
    private val assigneeId = UUID.randomUUID()
    private lateinit var reservationId: UUID

    @BeforeEach
    fun setUp() {
        reservationId = TransactionTemplate(transactionManager).execute {
            TransactionManager.current().exec("CREATE SCHEMA IF NOT EXISTS reservation")
            SchemaUtils.create(ReservationTable, ReservationConsultationTable)
            val reservation = ReservationEntity.create(
                member.id,
                UUID.randomUUID(),
                1,
                OffsetDateTime.now(),
                LocalDate.now().plusDays(30),
                OffsetDateTime.now().plusDays(7),
            )
            reservation.assigneeId = assigneeId
            ReservationConsultationEntity.create(reservation, ReservationStatus.CONSULTING, NOTE)
            reservation.id.value
        }
    }

    @Test
    fun `회원에게는 상담 메모와 담당자를 주지 않고 상담 상태와 시각만 준다`() {
        val detail = get("/api/v1/reservation/$reservationId", member)

        assertThat(detail.toString()).doesNotContain(NOTE, assigneeId.toString(), "note", "assigneeId")
        assertThat(detail.path("reservationId").asString()).isEqualTo(reservationId.toString())
        val consultation = detail.path("consultations").single()
        assertThat(consultation.propertyNames()).containsExactlyInAnyOrder("status", "createdAt")
        assertThat(consultation.path("status").asString()).isEqualTo("CONSULTING")
    }

    @Test
    fun `관리자에게는 상담 메모와 담당자를 준다`() {
        val detail = get("/api/v1/admin/reservation/reservations/$reservationId", admin)

        assertThat(detail.path("assigneeId").asString()).isEqualTo(assigneeId.toString())
        assertThat(detail.path("consultations").single().path("note").asString()).isEqualTo(NOTE)
    }

    private fun get(path: String, principal: MemberPrincipal): JsonNode {
        val request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:$port$path")).GET()
        sessionRepository.logIn(principal).forEach { (name, value) -> request.header(name, value) }
        val response = HttpClient.newHttpClient().send(request.build(), HttpResponse.BodyHandlers.ofString())
        assertThat(response.statusCode()).isEqualTo(200)

        return jsonMapper.readTree(response.body()).path("data")
    }

    private companion object {

        const val NOTE = "내부 상담 메모"
    }
}
