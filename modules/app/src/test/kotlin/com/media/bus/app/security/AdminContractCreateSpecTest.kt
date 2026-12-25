package com.media.bus.app.security

import com.media.bus.app.support.PartnerApiFixture
import com.media.bus.app.support.newTestStop
import com.media.bus.app.support.save
import com.media.bus.app.web.BusAppContextTest
import com.media.bus.contract.entity.member.MemberType
import com.media.bus.iam.audit.entity.AuditLogTable
import com.media.bus.reservation.contract.entity.ContractDetailEntity
import com.media.bus.reservation.contract.entity.ContractDetailTable
import com.media.bus.reservation.contract.entity.ContractEntity
import com.media.bus.reservation.contract.entity.ContractTable
import com.media.bus.reservation.contract.entity.enums.PaymentCycle
import com.media.bus.reservation.contract.entity.enums.PaymentMethod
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
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper
import java.math.BigDecimal
import java.net.http.HttpResponse
import java.time.Instant
import java.time.OffsetDateTime
import java.util.*

/** 관리자가 등록한 계약의 값이 빠짐없이 저장되고 없는 회원은 거절되는지 실제 요청과 DB(H2)로 확인한다 */
@BusAppContextTest
@DisplayName("관리자 계약 등록")
class AdminContractCreateSpecTest {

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
    fun `등록한 메모와 금액과 회원과 담당자와 기간이 계약 행과 조회 API에 그대로 있다`() {
        val headers = fixture.admin().headers
        val stopId = saveStop()
        val memberId = fixture.saveMember(MemberType.MEMBER).id
        val managerId = fixture.saveMember(MemberType.ADMIN_USER).id
        val period = mapOf("contractEndDate" to END.toString())

        val response = register(headers, stopId, memberId, managerId, period)

        fixture.assertSuccess(response)
        val created = fixture.data(response)
        assertThat(created.path("memberId").asString()).isEqualTo(memberId.toString())
        assertThat(contractsOf(stopId)).containsExactly(
            SavedContract(
                memberId,
                managerId,
                NAME,
                NOTE,
                START.toInstant(),
                END.toInstant(),
                TOTAL_AMOUNT,
                PAY_AMOUNT,
                PaymentCycle.QUARTERLY,
                PaymentMethod.BANK_TRANSFER,
            ),
        )
        val found = fixture.send("GET", "/admin/contract/${created.path("id").asString()}", headers)
        val searched = fixture.send("GET", "/admin/contract?memberId=$memberId", headers)
        listOf(found, searched).forEach(fixture::assertSuccess)
        val items = fixture.data(searched).path("items")
        assertThat(items.size()).isEqualTo(1)
        listOf(fixture.data(found), items.get(0)).forEach { assertView(it, stopId, memberId, managerId) }
    }

    @Test
    fun `종료 일시 대신 개월 수로 등록하면 그 개월 수만큼의 기간으로 저장된다`() {
        val stopId = saveStop()
        val memberId = fixture.saveMember(MemberType.MEMBER).id

        fixture.assertSuccess(register(fixture.admin().headers, stopId, memberId, null, mapOf("durationMonths" to 6)))

        val saved = contractsOf(stopId).single()
        assertThat(saved.start to saved.end).isEqualTo(START.toInstant() to START.plusMonths(6).toInstant())
    }

    @Test
    fun `없는 회원으로 등록하면 404이고 계약과 감사가 생기지 않는다`() {
        val admin = fixture.admin()
        val stopId = saveStop()

        val response = register(admin.headers, stopId, UUID.randomUUID(), null, mapOf("contractEndDate" to END.toString()))

        fixture.assertRejected(response, 404, "00256")
        assertThat(contractsOf(stopId)).isEmpty()
        assertThat(fixture.auditRows { AuditLogTable.actorId eq admin.member.id.toString() }).isEmpty()
    }

    /** 조회 응답의 값이 등록한 값과 같은지 확인한다. 메모는 응답에 없어 DB에서만 본다 */
    private fun assertView(
        view: JsonNode,
        stopId: UUID,
        memberId: UUID,
        managerId: UUID,
    ) {
        assertThat(
            listOf("stopId", "memberId", "managerId", "contractName", "paymentCycle", "paymentMethod").map { view.path(it).asString() },
        ).containsExactly(stopId.toString(), memberId.toString(), managerId.toString(), NAME, "QUARTERLY", "BANK_TRANSFER")
        assertThat(view.path("totalAmount").asString().toBigDecimal()).isEqualByComparingTo(TOTAL_AMOUNT)
        assertThat(view.path("payAmount").asString().toBigDecimal()).isEqualByComparingTo(PAY_AMOUNT)
    }

    private fun register(
        headers: Map<String, String>,
        stopId: UUID,
        memberId: UUID,
        managerId: UUID?,
        period: Map<String, Any>,
    ): HttpResponse<String> {
        val body = mapOf<String, Any?>(
            "stopId" to stopId.toString(),
            "contractName" to NAME,
            "totalAmount" to TOTAL_AMOUNT,
            "payAmount" to PAY_AMOUNT,
            "paymentCycle" to "QUARTERLY",
            "paymentMethod" to "BANK_TRANSFER",
            "memberId" to memberId.toString(),
            "note" to NOTE,
            "contractStartDate" to START.toString(),
            "managerId" to managerId?.toString(),
        ) + period

        return fixture.send("POST", "/admin/contract", headers, jsonMapper.writeValueAsString(body))
    }

    private fun saveStop(): UUID = fixture.inTransaction { newTestStop("테스트 정류소").save() }

    private fun contractsOf(stopId: UUID): List<SavedContract> = fixture.inTransaction {
        ContractEntity.find { ContractTable.stopId eq stopId }.map { contract ->
            val detail = ContractDetailEntity.find { ContractDetailTable.contractId eq contract.id.value }.single()
            SavedContract(
                contract.memberId,
                contract.managerId,
                contract.contractName,
                contract.note,
                contract.contractStartDate.toInstant(),
                contract.contractEndDate.toInstant(),
                detail.totalAmount,
                detail.payAmount,
                detail.paymentCycle,
                detail.paymentMethod,
            )
        }
    }

    private data class SavedContract(
        val memberId: UUID?,
        val managerId: UUID?,
        val contractName: String,
        val note: String?,
        val start: Instant,
        val end: Instant,
        val totalAmount: BigDecimal,
        val payAmount: BigDecimal?,
        val paymentCycle: PaymentCycle,
        val paymentMethod: PaymentMethod,
    )

    private companion object {

        const val NAME = "등록 값 확인 계약"
        const val NOTE = "등록할 때 적은 메모"
        val TOTAL_AMOUNT = BigDecimal("1234567.89")
        val PAY_AMOUNT = BigDecimal("308641.97")
        val START: OffsetDateTime = OffsetDateTime.parse("2027-03-01T00:00:00+09:00")
        val END: OffsetDateTime = OffsetDateTime.parse("2028-03-01T00:00:00+09:00")
    }
}
