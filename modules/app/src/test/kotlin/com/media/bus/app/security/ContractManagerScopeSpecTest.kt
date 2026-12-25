package com.media.bus.app.security

import com.media.bus.app.support.LoggedIn
import com.media.bus.app.support.PartnerApiFixture
import com.media.bus.app.support.newTestStop
import com.media.bus.app.support.save
import com.media.bus.app.web.BusAppContextTest
import com.media.bus.contract.entity.member.MemberType
import com.media.bus.contract.entity.member.Permission
import com.media.bus.contract.security.LoginSite
import com.media.bus.iam.audit.AuditAction
import com.media.bus.iam.audit.entity.AuditLogTable
import com.media.bus.reservation.contract.dto.request.CreateContractRequest
import com.media.bus.reservation.contract.entity.ContractDetailEntity
import com.media.bus.reservation.contract.entity.ContractDetailTable
import com.media.bus.reservation.contract.entity.ContractEntity
import com.media.bus.reservation.contract.entity.ContractTable
import com.media.bus.reservation.contract.entity.enums.ContractStatus
import com.media.bus.reservation.contract.entity.enums.PaymentCycle
import com.media.bus.reservation.contract.entity.enums.PaymentMethod
import com.media.bus.reservation.contract.entity.enums.PaymentStatus
import com.media.bus.reservation.reservation.dto.response.StopInfo
import com.media.bus.reservation.slot.StopSlot
import org.assertj.core.api.Assertions.assertThat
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
import java.math.BigDecimal
import java.net.http.HttpResponse
import java.time.Instant
import java.time.OffsetDateTime
import java.util.*

/** 담당자가 아닌 관리자와 쓰기 권한이 없는 관리자가 계약을 바꾸지 못하는지 실제 요청과 DB(H2)로 확인한다 */
@BusAppContextTest
@DisplayName("계약 변경의 담당자 제한과 쓰기 권한")
class ContractManagerScopeSpecTest {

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
    fun `일반 관리자는 남의 계약과 담당자 없는 계약의 상태와 납부를 바꿀 수 없고 값과 감사가 그대로다`() {
        assertOthersContractRejected(admin(MemberType.ADMIN_USER, Permission.READ, Permission.WRITE))
    }

    @Test
    fun `일반 관리자는 관리 권한이 있어도 남의 계약을 바꿀 수 없다`() {
        assertOthersContractRejected(admin(MemberType.ADMIN_USER, *Permission.entries.toTypedArray()))
    }

    @Test
    fun `관리 권한이 없는 개발자 관리자도 남의 계약을 바꿀 수 없다`() {
        assertOthersContractRejected(admin(MemberType.ADMIN_DEVELOPER, Permission.READ, Permission.WRITE))
    }

    @Test
    fun `일반 관리자는 자기가 등록한 계약의 상태와 납부를 바꾼다`() {
        val manager = admin(MemberType.ADMIN_USER, Permission.READ, Permission.WRITE)
        val stopId = saveStop()
        val created = register(manager, stopId)
        fixture.assertSuccess(created)
        val contractId = UUID.fromString(fixture.data(created).path("id").asString())

        assertThat(contractsOf(stopId)).containsExactly(contractId to manager.member.id)
        assertChanged(manager, contractId)
    }

    @Test
    fun `관리 권한이 있는 최고 관리자와 개발자 관리자는 남의 계약도 바꾼다`() {
        listOf(MemberType.ADMIN_MASTER, MemberType.ADMIN_DEVELOPER).forEach { type ->
            assertChanged(fixture.admin(type), saveContract(UUID.randomUUID()))
        }
    }

    @Test
    fun `읽기 권한만 있는 관리자는 계약을 등록할 수 없고 자기 계약의 상태와 납부도 바꿀 수 없다`() {
        val reader = admin(MemberType.ADMIN_USER, Permission.READ)
        val stopId = saveStop()
        val contractId = saveContract(reader.member.id)
        val before = stateOf(contractId)

        fixture.assertRejected(register(reader, stopId), 403, "00230")
        fixture.assertRejected(changeStatus(reader, contractId), 403, "00230")
        fixture.assertRejected(changePayment(reader, contractId), 403, "00230")

        assertThat(contractsOf(stopId)).isEmpty()
        assertThat(stateOf(contractId)).isEqualTo(before)
        assertThat(actionsBy(reader)).isEmpty()
    }

    /** 남의 계약과 담당자 없는 계약에 보낸 변경이 모두 C0002이고 DB와 감사가 그대로인지 확인한다 */
    private fun assertOthersContractRejected(requester: LoggedIn) {
        listOf(UUID.randomUUID(), null).forEach { managerId ->
            val contractId = saveContract(managerId)
            val before = stateOf(contractId)

            val responses = listOf(
                changeStatus(requester, contractId),
                changeStatus(requester, contractId, """{"status":"CANCELLED","cancelReason":"취소 사유"}"""),
                changePayment(requester, contractId),
                changePayment(requester, contractId, """{"paymentStatus":"UNPAID"}"""),
            )

            responses.forEach { fixture.assertRejected(it, 403, "C0002") }
            assertThat(before).isEqualTo(ContractState(ContractStatus.PENDING, null, PaymentStatus.PAID, "500000", PAID_AT.toInstant()))
            assertThat(stateOf(contractId)).isEqualTo(before)
        }

        assertThat(actionsBy(requester)).isEmpty()
    }

    /** 상태와 납부 변경이 성공하고 DB와 감사에 남는지 확인한다 */
    private fun assertChanged(requester: LoggedIn, contractId: UUID) {
        fixture.assertSuccess(changeStatus(requester, contractId))
        fixture.assertSuccess(changePayment(requester, contractId))

        val state = stateOf(contractId)
        assertThat(Triple(state.status, state.paymentStatus, state.paidAmount))
            .isEqualTo(Triple(ContractStatus.ACTIVE, PaymentStatus.PAID, "900000"))
        assertThat(fixture.auditRows { AuditLogTable.targetId eq contractId.toString() }.map { it.action to it.actorId })
            .contains(
                AuditAction.CONTRACT_STATUS_CHANGE to requester.member.id.toString(),
                AuditAction.CONTRACT_PAYMENT_CHANGE to requester.member.id.toString(),
            )
    }

    private fun admin(type: MemberType, vararg permissions: Permission): LoggedIn =
        fixture.loggedIn(fixture.saveMember(type), type, LoginSite.ADMIN, permissions.toSet())

    private fun changeStatus(
        requester: LoggedIn,
        contractId: UUID,
        body: String = """{"status":"ACTIVE"}""",
    ): HttpResponse<String> = fixture.send("PUT", "/admin/contract/$contractId/status", requester.headers, body)

    private fun changePayment(
        requester: LoggedIn,
        contractId: UUID,
        body: String = """{"paymentStatus":"PAID","paidAmount":900000}""",
    ): HttpResponse<String> = fixture.send("PUT", "/admin/contract/$contractId/payment-status", requester.headers, body)

    private fun register(requester: LoggedIn, stopId: UUID): HttpResponse<String> {
        val start = OffsetDateTime.now().plusDays(1)
        val body = """{"stopId":"$stopId","contractName":"테스트 계약","totalAmount":1000000,"paymentCycle":"MONTHLY",
            "paymentMethod":"CARD","contractStartDate":"$start","contractEndDate":"${start.plusMonths(1)}"}"""

        return fixture.send("POST", "/admin/contract", requester.headers, body)
    }

    private fun saveStop(): UUID = fixture.inTransaction { newTestStop("테스트 정류소").save() }

    /** 대기 상태이고 50만 원을 낸 계약을 DB에 직접 만든다 */
    private fun saveContract(managerId: UUID?): UUID = fixture.inTransaction {
        val stop = newTestStop("테스트 정류소")
        val start = OffsetDateTime.now().plusDays(1)
        val end = start.plusMonths(1)
        val request = CreateContractRequest(
            stopId = stop.save(),
            contractName = "테스트 계약",
            totalAmount = BigDecimal(1_000_000),
            payAmount = null,
            paymentCycle = PaymentCycle.MONTHLY,
            paymentMethod = PaymentMethod.CARD,
            memberId = null,
            note = null,
            contractStartDate = start,
            contractEndDate = end,
            managerId = managerId,
        )
        val contract = ContractEntity.create(
            StopInfo(request.stopId, stop.stopId, stop.name, stop.arsNo, true),
            request,
            StopSlot.DEFAULT_NO,
            end,
        )
        ContractDetailEntity.create(contract, request, BigDecimal(1_000_000))
            .changePaymentStatus(PaymentStatus.PAID, BigDecimal(500_000), PAID_AT, PAID_AT)
        contract.id.value
    }

    private fun stateOf(contractId: UUID): ContractState = fixture.inTransaction {
        val contract = ContractEntity[contractId]
        val detail = ContractDetailEntity.find { ContractDetailTable.contractId eq contractId }.single()
        ContractState(
            contract.status,
            contract.cancelReason,
            detail.paymentStatus,
            detail.paidAmount?.stripTrailingZeros()?.toPlainString(),
            detail.paidAt?.toInstant(),
        )
    }

    private fun contractsOf(stopId: UUID): List<Pair<UUID, UUID?>> =
        fixture.inTransaction { ContractEntity.find { ContractTable.stopId eq stopId }.map { it.id.value to it.managerId } }

    private fun actionsBy(requester: LoggedIn): List<String> =
        fixture.auditRows { AuditLogTable.actorId eq requester.member.id.toString() }.map { it.action }

    private data class ContractState(
        val status: ContractStatus,
        val cancelReason: String?,
        val paymentStatus: PaymentStatus,
        val paidAmount: String?,
        val paidAt: Instant?,
    )

    private companion object {

        val PAID_AT: OffsetDateTime = OffsetDateTime.parse("2026-12-01T10:00:00+09:00")
    }
}
