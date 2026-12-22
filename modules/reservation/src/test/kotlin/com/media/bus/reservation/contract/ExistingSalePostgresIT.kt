package com.media.bus.reservation.contract

import com.media.bus.reservation.contract.dto.request.CreateContractRequest
import com.media.bus.reservation.contract.entity.enums.ContractOrigin
import com.media.bus.reservation.contract.entity.enums.ExistingSaleOutcome
import com.media.bus.reservation.contract.entity.enums.PaymentCycle
import com.media.bus.reservation.contract.entity.enums.PaymentMethod
import com.media.bus.reservation.reservation.dto.response.StopInfo
import com.media.bus.reservation.reservation.entity.enums.BookingChannel
import com.media.bus.reservation.reservation.entity.enums.ReservationStatus
import com.media.bus.reservation.support.BookingTestEnv
import com.media.bus.reservation.support.ExistingSaleTestEnv
import com.media.bus.reservation.support.kst
import com.media.bus.reservation.support.race
import com.media.bus.reservation.support.today
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.junit.jupiter.api.Timeout
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable
import org.springframework.jdbc.datasource.DriverManagerDataSource
import java.math.BigDecimal
import java.sql.SQLException
import java.util.*

/** 기존 판매분의 changelog(V007)와 동시에 넣을 때 계약이 한 번만 생기는지를 본다 (실제 PostgreSQL 필요, 기본 비활성) */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@EnabledIfEnvironmentVariable(named = "RESERVATION_IT_JDBC_URL", matches = ".+")
@Timeout(120)
@DisplayName("기존 판매분 넣기 PostgreSQL 검증")
class ExistingSalePostgresIT {

    private val endDate = today().plusDays(30)

    private lateinit var raw: DriverManagerDataSource
    private lateinit var env: ExistingSaleTestEnv

    @BeforeAll
    fun setUp() {
        raw = dataSource()
        BookingTestEnv.migratePostgres(raw)
        env = ExistingSaleTestEnv(dataSource())
    }

    @AfterAll
    fun tearDown() = env.close()

    private fun dataSource() = DriverManagerDataSource(
        System.getenv("RESERVATION_IT_JDBC_URL"),
        System.getenv("RESERVATION_IT_DB_USER") ?: "postgres",
        System.getenv("RESERVATION_IT_DB_PASSWORD") ?: "it",
    )

    @Test
    fun `출처를 주지 않고 넣은 계약은 NORMAL이고 정해진 두 값이 아니면 CHECK로 막힌다`() {
        val stop = env.stop()
        val id = UUID.randomUUID()
        raw.connection.use { connection ->
            connection.prepareStatement(
                "INSERT INTO reservation.contract (id, stop_id, contract_name, status, contract_start_date, contract_end_date) " +
                    "VALUES (?, ?, '테스트 계약', 'ACTIVE', ?, ?)",
            ).use {
                it.setObject(1, id)
                it.setObject(2, stop.id)
                it.setObject(3, today().plusDays(400).kst())
                it.setObject(4, today().plusDays(500).kst())
                it.executeUpdate()
            }
        }

        assertThat(env.contractsOn(stop).single().origin).isEqualTo(ContractOrigin.NORMAL)
        val error = assertThrows<SQLException> { setOrigin(id, "OTHER") }
        assertThat(error.sqlState).isEqualTo("23514")
        setOrigin(id, ContractOrigin.EXISTING_SALE.name)
        assertThat(env.contractsOn(stop).single().origin).isEqualTo(ContractOrigin.EXISTING_SALE)
    }

    @Test
    fun `넣은 계약은 PostgreSQL에서도 넣은 날 0시부터 종료일 23시 59분 59초까지이고 0원으로 저장된다`() {
        val stop = env.stop()

        val result = env.existingSales.importAll(listOf(env.row(stop, endDate))).single()

        assertThat(result.outcome).isEqualTo(ExistingSaleOutcome.CREATED)
        val saved = env.contractsOn(stop).single()
        assertThat(saved.origin).isEqualTo(ContractOrigin.EXISTING_SALE)
        assertThat(saved.start).isAtSameInstantAs(today().kst())
        assertThat(saved.end).isAtSameInstantAs(endDate.plusDays(1).kst().minusSeconds(1))
        assertThat(saved.totalAmount).isZero()
    }

    @Test
    fun `같은 정류장을 여러 요청이 동시에 넣어도 계약은 하나만 생기고 나머지는 ALREADY_SOLD다`() {
        repeat(5) {
            val stop = env.stop()

            val outcomes = race(List(6) { { env.existingSales.importAll(listOf(env.row(stop, endDate))).single().outcome } })
                .map { it.getOrThrow() }

            assertThat(outcomes.count { it == ExistingSaleOutcome.CREATED }).isEqualTo(1)
            assertThat(outcomes.filter { it != ExistingSaleOutcome.CREATED }).hasSize(5).containsOnly(ExistingSaleOutcome.ALREADY_SOLD)
            assertThat(env.contractsOn(stop)).hasSize(1)
        }
    }

    @Test
    fun `두 요청이 같은 정류장들을 반대 순서로 동시에 넣어도 교착 없이 정류장마다 한 번만 넣는다`() {
        repeat(3) {
            val stops = List(4) { env.stop() }
            val forward = stops.map { env.row(it, endDate) }
            val backward = forward.reversed()

            val results = race(listOf({ env.existingSales.importAll(forward) }, { env.existingSales.importAll(backward) }))
                .map { it.getOrThrow() }

            val created = results.flatten().filter { it.outcome == ExistingSaleOutcome.CREATED }.map { it.stopId }
            assertThat(created).containsExactlyInAnyOrderElementsOf(stops.map { it.id })
            assertThat(results.flatten().filter { it.outcome != ExistingSaleOutcome.CREATED }.map { it.outcome })
                .hasSize(4).containsOnly(ExistingSaleOutcome.ALREADY_SOLD)
            assertThat(stops.map { env.contractsOn(it).size }).containsOnly(1)
        }
    }

    @Test
    fun `동시에 일반 계약이 저장되면 기존 판매분은 ALREADY_SOLD이거나 먼저 들어가고 겹친 계약은 생기지 않는다`() {
        repeat(5) {
            val stop = env.stop()

            val outcomes = race(
                listOf(
                    { env.existingSales.importAll(listOf(env.row(stop, endDate))).single().outcome.name },
                    {
                        overlappingContract(stop)
                        ContractOrigin.NORMAL.name
                    },
                ),
            )

            val sale = outcomes[0].getOrThrow()
            val contracts = env.contractsOn(stop)
            assertThat(contracts).hasSize(1)
            assertThat(sale).isIn(ExistingSaleOutcome.CREATED.name, ExistingSaleOutcome.ALREADY_SOLD.name)
            val expected = if (sale == ExistingSaleOutcome.CREATED.name) ContractOrigin.EXISTING_SALE else ContractOrigin.NORMAL
            assertThat(contracts.single().origin).isEqualTo(expected)
            assertThat(outcomes[1].isSuccess).isEqualTo(expected == ContractOrigin.NORMAL)
        }
    }

    @Test
    fun `부킹이 잡힌 정류장도 PostgreSQL에서 넣고 hasActiveBooking이 참이다`() {
        val booked = env.stop().also { env.insertBooking(it, ReservationStatus.PENDING, BookingChannel.PARTNER) }
        val free = env.stop()

        val results = env.existingSales.importAll(listOf(env.row(booked, endDate), env.row(free, endDate)))

        assertThat(results.map { it.outcome to it.hasActiveBooking })
            .containsExactly(ExistingSaleOutcome.CREATED to true, ExistingSaleOutcome.CREATED to false)
    }

    private fun overlappingContract(stop: StopInfo) {
        env.contractService.createContract(
            stop,
            CreateContractRequest(
                stopId = stop.id,
                contractName = "테스트 계약",
                totalAmount = BigDecimal("1000"),
                payAmount = null,
                paymentCycle = PaymentCycle.MONTHLY,
                paymentMethod = PaymentMethod.BANK_TRANSFER,
                memberId = null,
                note = null,
                contractStartDate = today().plusDays(1).kst(),
                contractEndDate = today().plusDays(10).kst(),
            ),
        )
    }

    private fun setOrigin(id: UUID, origin: String) {
        raw.connection.use { connection ->
            connection.prepareStatement("UPDATE reservation.contract SET origin = ? WHERE id = ?").use {
                it.setString(1, origin)
                it.setObject(2, id)
                it.executeUpdate()
            }
        }
    }
}
