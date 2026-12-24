package com.media.bus.iam.admin.service

import com.media.bus.common.exceptions.BusinessException
import com.media.bus.common.result.Result
import com.media.bus.iam.admin.entity.CommissionRateHistoryEntity
import com.media.bus.iam.admin.entity.CommissionRateHistoryTable
import com.media.bus.iam.admin.entity.ContractCommissionOverrideTable
import com.media.bus.iam.admin.entity.ManagerCommissionTable
import com.media.bus.iam.admin.entity.enums.CommissionChangeType
import com.media.bus.iam.admin.repository.CommissionRateHistoryRepository
import com.media.bus.iam.admin.repository.ContractCommissionOverrideRepository
import com.media.bus.iam.admin.repository.ManagerCommissionRepository
import com.media.bus.iam.auth.result.AuthResult
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.SchemaUtils
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import java.math.BigDecimal
import java.util.*

/** 영업사원 정산 비율과 변경 이력을 H2에 실제로 쓰고 읽어 확인한다 */
@DisplayName("AdminCommissionService")
class AdminCommissionServiceTest {

    private val db: Database = Database.connect(
        url = "jdbc:h2:mem:commission_${UUID.randomUUID().toString().take(8)};MODE=PostgreSQL;DB_CLOSE_DELAY=-1",
        driver = "org.h2.Driver",
    )

    private val service = AdminCommissionService(
        ManagerCommissionRepository(),
        ContractCommissionOverrideRepository(),
        CommissionRateHistoryRepository(),
    )

    private val memberId: UUID = UUID.randomUUID()
    private val adminId: UUID = UUID.randomUUID()
    private val contractId: UUID = UUID.randomUUID()

    init {
        transaction(db) {
            exec("CREATE SCHEMA IF NOT EXISTS auth")
            SchemaUtils.create(ManagerCommissionTable, ContractCommissionOverrideTable, CommissionRateHistoryTable)
        }
    }

    private fun <T> tx(block: () -> T): T = transaction(db) { block() }

    private fun assertRejected(expected: Result, block: () -> Unit) {
        assertThatThrownBy { tx(block) }
            .isInstanceOf(BusinessException::class.java)
            .extracting("result")
            .isEqualTo(expected)
    }

    private data class History(
        val changeType: CommissionChangeType,
        val previousRate: BigDecimal?,
        val newRate: BigDecimal,
        val changedBy: UUID,
        val contractId: UUID?,
        val reason: String?,
    )

    private fun List<CommissionRateHistoryEntity>.snapshot(): List<History> =
        map { History(it.changeType, it.previousRate, it.newRate, it.changedBy, it.contractId, it.reason) }

    @Test
    fun `처음 등록하면 기본 비율 10퍼센트와 이력 한 줄이 생긴다`() {
        val rate = tx { service.initManagerCommission(memberId).commissionRate }

        assertThat(rate).isEqualByComparingTo("10.00")
        assertThat(tx { service.getCommissionHistory(memberId).snapshot() }).singleElement().satisfies({
            assertThat(it.changeType).isEqualTo(CommissionChangeType.DEFAULT_RATE)
            assertThat(it.previousRate).isNull()
            assertThat(it.newRate).isEqualByComparingTo("10.00")
            assertThat(it.changedBy).isEqualTo(memberId)
        })
    }

    @Test
    fun `이미 등록된 영업사원은 COMMISSION_ALREADY_EXISTS 로 거절한다`() {
        tx { service.initManagerCommission(memberId) }

        assertRejected(AuthResult.COMMISSION_ALREADY_EXISTS) { service.initManagerCommission(memberId) }
    }

    @Test
    fun `기본 비율이 없으면 만들고 이력에는 만든 관리자를 남긴다`() {
        tx { service.ensureManagerCommission(memberId, adminId) }

        assertThat(tx { service.getManagerCommission(memberId).commissionRate }).isEqualByComparingTo("10.00")
        assertThat(tx { service.getCommissionHistory(memberId).snapshot() }).singleElement().satisfies({
            assertThat(it.changeType).isEqualTo(CommissionChangeType.DEFAULT_RATE)
            assertThat(it.previousRate).isNull()
            assertThat(it.changedBy).isEqualTo(adminId)
        })
    }

    @Test
    fun `이미 기본 비율이 있으면 값도 이력도 그대로 둔다`() {
        tx { service.initManagerCommission(memberId) }
        tx { service.updateManagerCommissionRate(memberId, BigDecimal("12.50"), adminId) }

        tx { service.ensureManagerCommission(memberId, adminId) }

        assertThat(tx { service.getManagerCommission(memberId).commissionRate }).isEqualByComparingTo("12.50")
        assertThat(tx { service.getCommissionHistory(memberId).snapshot() }).hasSize(2)
    }

    @Test
    fun `등록되지 않은 영업사원의 비율 조회와 변경은 COMMISSION_NOT_FOUND 로 거절한다`() {
        assertRejected(AuthResult.COMMISSION_NOT_FOUND) { service.getManagerCommission(memberId) }
        assertRejected(AuthResult.COMMISSION_NOT_FOUND) { service.updateManagerCommissionRate(memberId, BigDecimal("12.50"), adminId) }
    }

    @Test
    fun `기본 비율을 바꾸면 이전 값과 새 값, 바꾼 사람과 사유가 이력에 남는다`() {
        tx { service.initManagerCommission(memberId) }

        tx { service.updateManagerCommissionRate(memberId, BigDecimal("12.50"), adminId, "실적 반영") }

        assertThat(tx { service.getManagerCommission(memberId).commissionRate }).isEqualByComparingTo("12.50")
        val changed = tx { service.getCommissionHistory(memberId).snapshot() }.single { it.changedBy == adminId }
        assertThat(changed.previousRate).isEqualByComparingTo("10.00")
        assertThat(changed.newRate).isEqualByComparingTo("12.50")
        assertThat(changed.reason).isEqualTo("실적 반영")
        assertThat(changed.contractId).isNull()
    }

    @Test
    fun `계약 오버라이드가 없으면 null 을 돌려준다`() {
        assertThat(tx { service.getContractCommissionOverride(contractId) }).isNull()
    }

    @Test
    fun `계약 오버라이드를 처음 넣으면 이전 값 없이 이력이 남는다`() {
        tx { service.upsertContractCommissionOverride(contractId, memberId, BigDecimal("15.00"), adminId, "특약") }

        assertThat(tx { service.getContractCommissionOverride(contractId)?.commissionRate }).isEqualByComparingTo("15.00")
        assertThat(tx { service.getContractCommissionHistory(contractId).snapshot() }).singleElement().satisfies({
            assertThat(it.changeType).isEqualTo(CommissionChangeType.CONTRACT_OVERRIDE)
            assertThat(it.previousRate).isNull()
            assertThat(it.newRate).isEqualByComparingTo("15.00")
            assertThat(it.contractId).isEqualTo(contractId)
            assertThat(it.reason).isEqualTo("특약")
        })
    }

    @Test
    fun `계약 오버라이드를 다시 넣으면 같은 줄을 고치고 이전 값을 이력에 남긴다`() {
        val otherAdminId = UUID.randomUUID()
        tx { service.upsertContractCommissionOverride(contractId, memberId, BigDecimal("15.00"), adminId) }

        tx { service.upsertContractCommissionOverride(contractId, memberId, BigDecimal("8.00"), otherAdminId) }

        val override = tx { service.getContractCommissionOverride(contractId)?.let { it.commissionRate to it.updatedBy } }
        assertThat(override?.first).isEqualByComparingTo("8.00")
        assertThat(override?.second).isEqualTo(otherAdminId)
        val second = tx { service.getContractCommissionHistory(contractId).snapshot() }.single { it.changedBy == otherAdminId }
        assertThat(second.previousRate).isEqualByComparingTo("15.00")
        assertThat(second.newRate).isEqualByComparingTo("8.00")
    }

    @Test
    fun `적용 비율은 계약 오버라이드, 영업사원 기본 비율, 전체 기본값 순으로 정한다`() {
        assertThat(tx { service.resolveEffectiveRate(memberId, contractId) }).isEqualByComparingTo("10.00")

        tx {
            service.initManagerCommission(memberId)
            service.updateManagerCommissionRate(memberId, BigDecimal("12.50"), adminId)
        }
        assertThat(tx { service.resolveEffectiveRate(memberId, contractId) }).isEqualByComparingTo("12.50")

        tx { service.upsertContractCommissionOverride(contractId, memberId, BigDecimal("15.00"), adminId) }
        assertThat(tx { service.resolveEffectiveRate(memberId, contractId) }).isEqualByComparingTo("15.00")
        assertThat(tx { service.resolveEffectiveRate(memberId) }).isEqualByComparingTo("12.50")
    }
}
