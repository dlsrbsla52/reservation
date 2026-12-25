package com.media.bus.reservation.contract

import com.media.bus.common.persistence.SQLSTATE_EXCLUSION_VIOLATION
import com.media.bus.reservation.contract.entity.enums.ContractStatus
import com.media.bus.reservation.support.*
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.catchThrowable
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.junit.jupiter.api.Timeout
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable
import java.time.OffsetDateTime

/** 정류장 잠금과 겹침 조회를 거치지 않고 바로 넣은 계약도 DB 제외 제약이 막는다 (실제 PostgreSQL 필요, 기본 비활성) */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@EnabledIfEnvironmentVariable(named = "RESERVATION_IT_JDBC_URL", matches = ".+")
@Timeout(120)
@DisplayName("계약 기간 제외 제약")
class ContractPeriodConstraintPostgresIT {

    private val start = OffsetDateTime.parse("2027-03-10T00:00:00+09:00")
    private val end = OffsetDateTime.parse("2027-03-20T00:00:00+09:00")

    private lateinit var postgres: PostgresIt
    private lateinit var env: BookingTestEnv

    @BeforeAll
    fun setUp() {
        postgres = PostgresIt("reservation_it_contract_period")
        env = BookingTestEnv(postgres.dataSource())
    }

    @AfterAll
    fun tearDown() {
        postgres.close()
        env.close()
    }

    @Test
    fun `기간이 겹치는 점유 계약은 23P01로 막고 먼저 넣은 계약만 남는다`() {
        val occupying = listOf(ContractStatus.PENDING, ContractStatus.ACTIVE)

        occupying.flatMap { first -> occupying.map { second -> first to second } }.forEach { (first, second) ->
            val stop = env.stop()
            val saved = env.insertContract(stop, start, end, first)

            val error = catchThrowable { env.insertContract(stop, end.minusSeconds(1), end.plusDays(5), second) }

            assertThat(sqlStateOf(error)).describedAs("$first, $second").isEqualTo(SQLSTATE_EXCLUSION_VIOLATION)
            assertThat(error).hasStackTraceContaining("ex_contract_slot_period")
            assertThat(env.contractsOn(stop).map { it.id }).containsExactly(saved)
        }
    }

    @Test
    fun `맞닿은 기간의 계약은 막지 않는다`() {
        val stop = env.stop()

        val ids = listOf(
            env.insertContract(stop, start, end),
            env.insertContract(stop, end, end.plusDays(5)),
            env.insertContract(stop, start.minusDays(5), start),
        )

        assertThat(env.contractsOn(stop).map { it.id }).containsExactlyInAnyOrderElementsOf(ids)
    }

    @Test
    fun `취소되거나 만료된 계약과 겹치는 계약은 막지 않는다`() {
        val stop = env.stop()

        val ids = listOf(ContractStatus.CANCELLED, ContractStatus.EXPIRED, ContractStatus.ACTIVE, ContractStatus.CANCELLED)
            .map { env.insertContract(stop, start, end, it) }

        assertThat(env.contractsOn(stop).map { it.id }).containsExactlyInAnyOrderElementsOf(ids)
    }
}
