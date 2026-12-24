package com.media.bus.reservation.contract.service

import com.media.bus.reservation.contract.entity.ContractTable
import com.media.bus.reservation.support.BookingTestEnv
import org.assertj.core.api.Assertions.assertThat
import org.jetbrains.exposed.v1.core.inList
import org.jetbrains.exposed.v1.jdbc.update
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import java.time.OffsetDateTime
import java.util.*

/** 한꺼번에 만든 계약처럼 생성 일시가 같아도 쪽을 넘길 때 빠지거나 겹치지 않는다 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@DisplayName("계약 목록 순서")
class ContractListOrderTest {

    private val env = BookingTestEnv.h2()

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

    private fun contractsCreatedTogether(memberId: UUID): List<UUID> {
        val start = OffsetDateTime.parse("2027-01-01T00:00:00+09:00")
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
