package com.media.bus.iam.admin.service

import com.media.bus.iam.admin.entity.CommissionRateHistoryTable
import com.media.bus.iam.admin.entity.ContractCommissionOverrideTable
import com.media.bus.iam.admin.entity.ManagerCommissionTable
import com.media.bus.iam.admin.repository.CommissionRateHistoryRepository
import com.media.bus.iam.admin.repository.ContractCommissionOverrideRepository
import com.media.bus.iam.admin.repository.ManagerCommissionRepository
import org.assertj.core.api.Assertions.assertThat
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.SchemaUtils
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.jetbrains.exposed.v1.jdbc.update
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import java.math.BigDecimal
import java.time.Instant
import java.time.OffsetDateTime
import java.util.*

/** 정산 비율을 저장된 값과 같은 값으로 다시 저장하면 이력과 수정 시각이 바뀌지 않는지 H2로 확인한다 */
@DisplayName("정산 비율 같은 값 재저장")
class CommissionSameRateSpecTest {

    private val db: Database = Database.connect(
        url = "jdbc:h2:mem:commission_same_${UUID.randomUUID().toString().take(8)};MODE=PostgreSQL;DB_CLOSE_DELAY=-1",
        driver = "org.h2.Driver",
    )

    private val service = AdminCommissionService(
        ManagerCommissionRepository(),
        ContractCommissionOverrideRepository(),
        CommissionRateHistoryRepository(),
    )

    private val memberId: UUID = UUID.randomUUID()
    private val contractId: UUID = UUID.randomUUID()
    private val adminId: UUID = UUID.randomUUID()
    private val otherAdminId: UUID = UUID.randomUUID()

    init {
        transaction(db) {
            exec("CREATE SCHEMA IF NOT EXISTS auth")
            SchemaUtils.create(ManagerCommissionTable, ContractCommissionOverrideTable, CommissionRateHistoryTable)
        }
    }

    @Test
    fun `기본 비율을 표기만 다른 같은 값으로 저장하면 이력과 수정 시각이 그대로고 저장된 비율을 돌려준다`() {
        givenManagerCommission()

        val returned = listOf("10", "10.0", "10.00").map { updateManagerRate(it, adminId) }

        assertThat(returned).containsExactly("10.00", "10.00", "10.00")
        assertThat(managerHistories()).containsExactly(History(null, "10.00", memberId))
        assertThat(managerUpdatedAt()).isEqualTo(PAST.toInstant())
    }

    @Test
    fun `기본 비율이 같으면 바꾸는 사람이나 사유가 달라도 이력과 수정 시각이 그대로다`() {
        givenManagerCommission()

        updateManagerRate("10", adminId, "첫 번째 사유")
        updateManagerRate("10", otherAdminId, "두 번째 사유")

        assertThat(managerHistories()).containsExactly(History(null, "10.00", memberId))
        assertThat(managerUpdatedAt()).isEqualTo(PAST.toInstant())
    }

    @Test
    fun `기본 비율을 다른 값으로 바꾸면 이전 비율과 새 비율이 이력에 한 줄 남고 수정 시각이 갱신된다`() {
        givenManagerCommission()

        val returned = updateManagerRate("12.5", adminId)

        assertThat(BigDecimal(returned)).isEqualByComparingTo("12.50")
        assertThat(managerHistories())
            .containsExactlyInAnyOrder(History(null, "10.00", memberId), History("10.00", "12.50", adminId))
        assertThat(managerUpdatedAt()).isAfter(PAST.toInstant())
    }

    @Test
    fun `계약별 비율을 같은 비율과 담당자와 저장자로 다시 저장하면 표기가 달라도 이력과 수정 시각이 그대로다`() {
        givenContractOverride()

        listOf("15", "15.0", "15.00").forEach { saveOverride(it, adminId) }

        assertThat(contractHistories()).containsExactly(History(null, "15.00", adminId))
        assertThat(savedOverride()).isEqualTo(Override("15.00", adminId, PAST.toInstant()))
    }

    @Test
    fun `계약별 비율이 같아도 저장한 관리자가 다르면 저장자가 바뀌고 이력이 한 줄 는다`() {
        givenContractOverride()

        saveOverride("15", otherAdminId)

        assertThat(contractHistories())
            .containsExactlyInAnyOrder(History(null, "15.00", adminId), History("15.00", "15.00", otherAdminId))
        assertThat(savedOverride().rate).isEqualTo("15.00")
        assertThat(savedOverride().updatedBy).isEqualTo(otherAdminId)
    }

    private data class History(
        val previousRate: String?,
        val newRate: String,
        val changedBy: UUID,
    )

    private data class Override(
        val rate: String,
        val updatedBy: UUID,
        val updatedAt: Instant,
    )

    private fun <T> tx(block: () -> T): T = transaction(db) { block() }

    /** 기본 비율 10.00을 만들고 수정 시각을 과거로 돌려 놓는다 */
    private fun givenManagerCommission() {
        tx { service.initManagerCommission(memberId) }
        tx { ManagerCommissionTable.update({ ManagerCommissionTable.memberId eq memberId }) { it[updatedAt] = PAST } }
    }

    /** 계약별 비율 15.00을 만들고 수정 시각을 과거로 돌려 놓는다 */
    private fun givenContractOverride() {
        saveOverride("15.00", adminId)
        tx {
            ContractCommissionOverrideTable.update({ ContractCommissionOverrideTable.contractId eq contractId }) { it[updatedAt] = PAST }
        }
    }

    private fun updateManagerRate(
        rate: String,
        changedBy: UUID,
        reason: String? = null,
    ): String = tx { service.updateManagerCommissionRate(memberId, BigDecimal(rate), changedBy, reason).commissionRate.toPlainString() }

    private fun saveOverride(rate: String, changedBy: UUID) {
        tx { service.upsertContractCommissionOverride(contractId, memberId, BigDecimal(rate), changedBy) }
    }

    private fun managerHistories(): List<History> = histories().filter { it.first == null }.map { it.second }

    private fun contractHistories(): List<History> = histories().filter { it.first == contractId }.map { it.second }

    private fun histories(): List<Pair<UUID?, History>> = tx {
        CommissionRateHistoryTable.selectAll().map {
            it[CommissionRateHistoryTable.contractId] to History(
                it[CommissionRateHistoryTable.previousRate]?.toPlainString(),
                it[CommissionRateHistoryTable.newRate].toPlainString(),
                it[CommissionRateHistoryTable.changedBy],
            )
        }
    }

    private fun managerUpdatedAt(): Instant = tx {
        ManagerCommissionTable.selectAll().single()[ManagerCommissionTable.updatedAt].toInstant()
    }

    private fun savedOverride(): Override = tx {
        ContractCommissionOverrideTable.selectAll().single().let {
            Override(
                it[ContractCommissionOverrideTable.commissionRate].toPlainString(),
                it[ContractCommissionOverrideTable.updatedBy],
                it[ContractCommissionOverrideTable.updatedAt].toInstant(),
            )
        }
    }

    private companion object {

        val PAST: OffsetDateTime = OffsetDateTime.parse("2020-01-01T00:00:00+09:00")
    }
}
