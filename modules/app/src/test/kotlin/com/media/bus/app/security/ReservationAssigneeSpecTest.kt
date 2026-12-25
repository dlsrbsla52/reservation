package com.media.bus.app.security

import com.media.bus.app.support.AuditRow
import com.media.bus.app.support.PartnerApiFixture
import com.media.bus.app.web.BusAppContextTest
import com.media.bus.contract.entity.member.MemberType
import com.media.bus.iam.audit.AuditAction
import com.media.bus.iam.audit.entity.AuditLogTable
import com.media.bus.iam.auth.entity.MemberRoleEntity
import com.media.bus.iam.auth.entity.MemberRoleTable
import com.media.bus.iam.auth.entity.RoleEntity
import com.media.bus.iam.auth.entity.RoleTable
import com.media.bus.iam.member.entity.MemberEntity
import com.media.bus.iam.member.entity.enumerated.MemberStatus
import com.media.bus.reservation.contract.entity.ContractEntity
import com.media.bus.reservation.contract.entity.ContractTable
import com.media.bus.reservation.reservation.entity.ReservationEntity
import com.media.bus.reservation.reservation.entity.enums.ReservationStatus
import com.media.bus.stop.dto.request.SimpleStopCreateRequest
import com.media.bus.stop.entity.StopEntity
import com.media.bus.stop.entity.enums.StopType
import org.assertj.core.api.Assertions.assertThat
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.core.env.Environment
import org.springframework.security.crypto.password.PasswordEncoder
import org.springframework.session.FindByIndexNameSessionRepository
import org.springframework.session.MapSession
import org.springframework.transaction.PlatformTransactionManager
import tools.jackson.databind.json.JsonMapper
import java.net.http.HttpResponse
import java.time.LocalDate
import java.time.OffsetDateTime
import java.util.*

/** 활성 관리자만 예약 담당자가 되고, 계약으로 전환할 때 담당자를 다시 확인하는지 실제 요청과 DB(H2)로 확인한다 */
@BusAppContextTest
@DisplayName("예약 담당자 배정과 계약 전환")
class ReservationAssigneeSpecTest {

    @Autowired
    private lateinit var environment: Environment

    @Autowired
    private lateinit var transactionManager: PlatformTransactionManager

    @Autowired
    private lateinit var sessionRepository: FindByIndexNameSessionRepository<MapSession>

    @Autowired
    private lateinit var passwordEncoder: PasswordEncoder

    @Autowired
    private lateinit var jsonMapper: JsonMapper

    private lateinit var fixture: PartnerApiFixture

    @BeforeEach
    fun setUp() {
        fixture = PartnerApiFixture(environment, transactionManager, sessionRepository, passwordEncoder, jsonMapper)
        fixture.prepareTables()
    }

    @Test
    fun `활성 관리자는 유형과 상관없이 담당자로 배정되고 감사가 남는다`() {
        val requester = fixture.admin()

        ADMIN_TYPES.forEach { type ->
            val reservation = saveReservation()
            val assignee = fixture.saveMember(type).id

            fixture.assertSuccess(assign(requester.headers, reservation.id, assignee))

            assertThat(assigneeOf(reservation.id)).describedAs("$type").isEqualTo(assignee)
            val audit = assignAudits(reservation.id).single()
            assertThat(audit.actorId).isEqualTo(requester.member.id.toString())
            assertThat(fixture.json(audit.detail).path("after").path("assigneeId").asString()).isEqualTo(assignee.toString())
        }
    }

    @Test
    fun `최고 관리자가 아닌 개발자 관리자도 다른 활성 관리자를 배정한다`() {
        val developer = fixture.admin(MemberType.ADMIN_DEVELOPER)

        ADMIN_TYPES.forEach { type ->
            val reservation = saveReservation()
            val assignee = fixture.saveMember(type).id

            fixture.assertSuccess(assign(developer.headers, reservation.id, assignee))

            assertThat(assigneeOf(reservation.id)).describedAs("$type").isEqualTo(assignee)
        }
    }

    @Test
    fun `일반 회원과 파트너 계정은 배정할 수 없고 앞의 배정과 감사가 그대로다`() {
        assertAssignRejected(listOf(MemberType.MEMBER, MemberType.BUSINESS, MemberType.PARTNER).map { fixture.saveMember(it).id })
    }

    @Test
    fun `정지되거나 비활성인 관리자는 배정할 수 없고 앞의 배정과 감사가 그대로다`() {
        val stopped = ADMIN_TYPES.flatMap { type ->
            listOf(MemberStatus.SUSPENDED, MemberStatus.INACTIVE).map { status ->
                fixture.saveMember(type).id.also { changeStatus(it, status) }
            }
        }

        assertAssignRejected(stopped)
    }

    @Test
    fun `없는 회원을 배정하면 직접 계약 등록이 없는 담당자에게 주는 코드와 상태로 거절한다`() {
        val headers = fixture.admin().headers
        val reservation = saveReservation()
        val missing = UUID.randomUUID()
        val contract = fixture.send("POST", "/admin/contract", headers, contractBody(saveStop(), missing))

        val response = assign(headers, reservation.id, missing)

        fixture.assertRejected(contract, 404, "00256")
        fixture.assertRejected(response, contract.statusCode(), fixture.code(contract))
        assertThat(assigneeOf(reservation.id)).isNull()
        assertThat(assignAudits(reservation.id)).isEmpty()
    }

    @Test
    fun `배정한 뒤 담당자가 정지되면 계약으로 전환할 수 없고 예약이 그대로다`() {
        assertCompleteRejectedAfter { changeStatus(it, MemberStatus.SUSPENDED) }
    }

    @Test
    fun `배정한 뒤 담당자가 일반 회원으로 바뀌면 계약으로 전환할 수 없고 예약이 그대로다`() {
        assertCompleteRejectedAfter(::changeToMember)
    }

    @Test
    fun `배정이 없는 예약은 담당자가 없는 계약으로 전환된다`() {
        val headers = fixture.admin().headers
        val reservation = saveReservation()
        startConsulting(headers, reservation.id)

        fixture.assertSuccess(complete(headers, reservation.id))

        assertThat(statusOf(reservation.id)).isEqualTo(ReservationStatus.COMPLETED)
        assertThat(managersOfContracts(reservation.stopId)).containsExactly(null)
    }

    @Test
    fun `활성 관리자가 배정된 예약은 그 관리자가 담당하는 계약으로 전환된다`() {
        val headers = fixture.admin().headers

        ADMIN_TYPES.forEach { type ->
            val reservation = saveReservation()
            val assignee = fixture.saveMember(type).id
            fixture.assertSuccess(assign(headers, reservation.id, assignee))
            startConsulting(headers, reservation.id)

            fixture.assertSuccess(complete(headers, reservation.id))

            assertThat(statusOf(reservation.id)).describedAs("$type").isEqualTo(ReservationStatus.COMPLETED)
            assertThat(managersOfContracts(reservation.stopId)).describedAs("$type").containsExactly(assignee)
        }
    }

    /** 활성 관리자가 배정된 예약에 담당자가 될 수 없는 회원을 넣으면 A0029이고 앞의 배정과 감사만 남는지 확인한다 */
    private fun assertAssignRejected(memberIds: List<UUID>) {
        val headers = fixture.admin().headers
        val reservation = saveReservation()
        val current = fixture.saveMember(MemberType.ADMIN_USER).id
        fixture.assertSuccess(assign(headers, reservation.id, current))

        memberIds.forEach { memberId ->
            fixture.assertRejected(assign(headers, reservation.id, memberId), 400, "A0029")
            assertThat(assigneeOf(reservation.id)).isEqualTo(current)
        }

        assertThat(assignAudits(reservation.id)).hasSize(1)
    }

    /** 배정과 상담 시작 뒤 담당자를 바꾸면 전환이 A0029이고 계약과 상태 변경과 완료 감사가 없는지 확인한다 */
    private fun assertCompleteRejectedAfter(changeAssignee: (UUID) -> Unit) {
        val headers = fixture.admin().headers
        val reservation = saveReservation()
        val assignee = fixture.saveMember(MemberType.ADMIN_USER).id
        fixture.assertSuccess(assign(headers, reservation.id, assignee))
        startConsulting(headers, reservation.id)
        changeAssignee(assignee)

        val response = complete(headers, reservation.id)

        fixture.assertRejected(response, 400, "A0029")
        assertThat(managersOfContracts(reservation.stopId)).isEmpty()
        assertThat(statusOf(reservation.id)).isEqualTo(ReservationStatus.CONSULTING)
        assertThat(audits(reservation.id, AuditAction.RESERVATION_COMPLETE)).isEmpty()
    }

    private fun assign(
        headers: Map<String, String>,
        reservationId: UUID,
        assigneeId: UUID,
    ): HttpResponse<String> =
        fixture.send("PUT", "/admin/reservation/reservations/$reservationId/assignee", headers, """{"assigneeId":"$assigneeId"}""")

    private fun startConsulting(headers: Map<String, String>, reservationId: UUID) = fixture.assertSuccess(
        fixture.send("PUT", "/admin/reservation/reservations/$reservationId/status", headers, """{"status":"CONSULTING"}"""),
    )

    private fun complete(headers: Map<String, String>, reservationId: UUID): HttpResponse<String> =
        fixture.send("POST", "/admin/reservation/reservations/$reservationId/complete-to-contract", headers, contractBody())

    private fun contractBody(stopId: UUID? = null, managerId: UUID? = null): String {
        val start = OffsetDateTime.now().plusDays(1)
        val body = mapOf<String, Any>(
            "contractName" to "테스트 계약",
            "totalAmount" to 1_000_000,
            "paymentCycle" to "MONTHLY",
            "paymentMethod" to "CARD",
            "contractStartDate" to start.toString(),
            "contractEndDate" to start.plusMonths(1).toString(),
        ) + listOfNotNull(stopId?.let { "stopId" to it.toString() }, managerId?.let { "managerId" to it.toString() })

        return jsonMapper.writeValueAsString(body)
    }

    private fun changeStatus(memberId: UUID, status: MemberStatus) = fixture.inTransaction { MemberEntity[memberId].status = status }

    private fun changeToMember(memberId: UUID) = fixture.inTransaction {
        val role = RoleEntity.find { RoleTable.name eq MemberType.MEMBER.name }.single()
        MemberRoleEntity.find { MemberRoleTable.memberId eq memberId }.single().role = role
    }

    private fun assigneeOf(reservationId: UUID): UUID? =
        fixture.inTransaction { listOf(ReservationEntity[reservationId].assigneeId) }.single()

    private fun statusOf(reservationId: UUID): ReservationStatus = fixture.inTransaction { ReservationEntity[reservationId].status }

    private fun managersOfContracts(stopId: UUID): List<UUID?> =
        fixture.inTransaction { ContractEntity.find { ContractTable.stopId eq stopId }.map { it.managerId } }

    private fun assignAudits(reservationId: UUID): List<AuditRow> = audits(reservationId, AuditAction.RESERVATION_ASSIGN)

    private fun audits(reservationId: UUID, action: String): List<AuditRow> =
        fixture.auditRows { (AuditLogTable.targetId eq reservationId.toString()) and (AuditLogTable.action eq action) }

    private fun saveStop(): UUID = fixture.inTransaction {
        val number = UUID.randomUUID().toString().take(8)
        val request = SimpleStopCreateRequest(number, "테스트 정류소", "126.9780", "37.5665", number, StopType.VILLAGE_BUS)
        StopEntity.createFromRequest(request, UUID.randomUUID()).id.value
    }

    private fun saveReservation(): SavedReservation {
        val stopId = saveStop()
        val memberId = fixture.saveMember(MemberType.MEMBER).id
        val id = fixture.inTransaction {
            ReservationEntity.create(
                memberId,
                stopId,
                1,
                OffsetDateTime.now(),
                LocalDate.now().plusDays(30),
                OffsetDateTime.now().plusDays(7),
            ).id.value
        }

        return SavedReservation(id, stopId)
    }

    private data class SavedReservation(
        val id: UUID,
        val stopId: UUID,
    )

    private companion object {

        val ADMIN_TYPES = listOf(MemberType.ADMIN_USER, MemberType.ADMIN_DEVELOPER, MemberType.ADMIN_MASTER)
    }
}
