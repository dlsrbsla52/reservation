package com.media.bus.reservation.contract.service

import com.media.bus.reservation.contract.dto.request.AdminContractSearchCondition
import com.media.bus.reservation.contract.entity.ContractTable
import com.media.bus.reservation.contract.entity.enums.ContractStatus
import com.media.bus.reservation.support.BookingTestEnv
import com.media.bus.reservation.support.insertContractRow
import org.assertj.core.api.Assertions.assertThat
import org.jetbrains.exposed.v1.core.inList
import org.jetbrains.exposed.v1.jdbc.update
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import java.time.OffsetDateTime
import java.util.*

/** 한꺼번에 만든 계약처럼 생성 일시가 같아도 쪽을 넘길 때 빠지거나 겹치지 않고, 조건에 맞는 계약만 목록과 건수에 넣는다 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@DisplayName("계약 목록의 순서와 조건")
class ContractListOrderTest {

    private val env = BookingTestEnv.h2()
    private val start = OffsetDateTime.parse("2027-01-01T00:00:00+09:00")

    @AfterAll
    fun tearDown() = env.close()

    @Test
    fun `생성 일시가 같으면 ID 내림차순이다`() {
        val memberId = UUID.randomUUID()
        val ids = contractsCreatedTogether(memberId)
        val expected = ids.sortedByDescending { it.toString() }

        val adminPages = ids.indices.map { env.contracts.getContractsByMemberId(memberId, it, 1).items.single().id }
        val memberPages = ids.indices.map { env.contractService.getMyContracts(memberId, it, 1).items.single().id }

        assertThat(adminPages).isEqualTo(expected)
        assertThat(memberPages).isEqualTo(expected)
    }

    @Test
    fun `회원별 조회는 다른 회원과 비회원의 계약을 목록과 건수에 넣지 않는다`() {
        val memberId = UUID.randomUUID()
        val mine = List(2) { contract(memberId) }
        contract(UUID.randomUUID())
        contract(null)

        val admin = env.contracts.getContractsByMemberId(memberId, 0, 20)
        val member = env.contractService.getMyContracts(memberId, 0, 20)

        assertThat(admin.items.map { it.id }).containsExactlyInAnyOrderElementsOf(mine)
        assertThat(member.items.map { it.id }).containsExactlyInAnyOrderElementsOf(mine)
        assertThat(listOf(admin.totalCnt, member.totalCnt)).containsOnly(2L)
    }

    @Test
    fun `상태와 계약명은 각각 거르고 함께 주면 둘 다 맞는 계약만 찾는다`() {
        val memberId = UUID.randomUUID()
        val both = contract(memberId, ContractStatus.ACTIVE, "봄 검색대상 계약")
        val statusOnly = contract(memberId, ContractStatus.ACTIVE, "다른 계약")
        val nameOnly = contract(memberId, ContractStatus.CANCELLED, "검색대상")

        assertFound(AdminContractSearchCondition(memberId, status = ContractStatus.ACTIVE), both, statusOnly)
        assertFound(AdminContractSearchCondition(memberId, keyword = "검색대상"), both, nameOnly)
        assertFound(AdminContractSearchCondition(memberId, status = ContractStatus.ACTIVE, keyword = "검색대상"), both)
    }

    private fun assertFound(condition: AdminContractSearchCondition, vararg expected: UUID) {
        val found = env.contracts.searchContracts(condition, 0, 20)

        assertThat(found.items.map { it.id }).containsExactlyInAnyOrder(*expected)
        assertThat(found.totalCnt).isEqualTo(expected.size.toLong())
    }

    private fun contract(
        memberId: UUID?,
        status: ContractStatus = ContractStatus.ACTIVE,
        name: String = "테스트 계약",
    ): UUID = env.insertContractRow(env.stop(), start, start.plusMonths(1), status, memberId, name)

    private fun contractsCreatedTogether(memberId: UUID): List<UUID> {
        val ids = List(5) { env.contracts.createContract(contractRequestOf(env.stop(), start, months = 1)).id }
        env.tx {
            ContractTable.update({ ContractTable.id inList ids }) {
                it[ContractTable.memberId] = memberId
                it[createdAt] = start
            }
        }

        return ids
    }
}
