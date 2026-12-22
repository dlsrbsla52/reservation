package com.media.bus.reservation.contract

import com.media.bus.common.exceptions.BusinessException
import com.media.bus.reservation.booking.dto.PartnerBookingItem
import com.media.bus.reservation.booking.lock.BookingLockKey
import com.media.bus.reservation.contract.dto.response.ExistingSaleRowResult
import com.media.bus.reservation.contract.entity.enums.ContractOrigin
import com.media.bus.reservation.contract.entity.enums.ExistingSaleOutcome
import com.media.bus.reservation.contract.result.ContractResult
import com.media.bus.reservation.reservation.dto.response.CreateReservationResponse
import com.media.bus.reservation.reservation.dto.response.StopInfo
import com.media.bus.reservation.reservation.entity.enums.ReservationStatus
import com.media.bus.reservation.reservation.result.ReservationResult
import com.media.bus.reservation.slot.StopSlot
import com.media.bus.reservation.support.BookingTestEnv
import com.media.bus.reservation.support.ExistingSaleTestEnv
import com.media.bus.reservation.support.InMemoryHoldGate.Mode
import com.media.bus.reservation.support.today
import org.assertj.core.api.Assertions.assertThat
import org.awaitility.Awaitility.await
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.junit.jupiter.api.Timeout
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable
import org.springframework.jdbc.datasource.DriverManagerDataSource
import java.time.Duration
import java.util.*
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit

/** 기존 판매분 넣기가 정류장 잠금을 거쳐 부킹·회원 예약·일반 계약과 차례로 처리되는지 본다 (실제 PostgreSQL 필요, 기본 비활성) */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@EnabledIfEnvironmentVariable(named = "RESERVATION_IT_JDBC_URL", matches = ".+")
@Timeout(120)
@DisplayName("기존 판매분 넣기의 정류장 잠금 순서")
class ExistingSaleLockOrderPostgresIT {

    private val connectionName = "existing-sale-it-${UUID.randomUUID().toString().take(8)}"
    private val pool = Executors.newCachedThreadPool()
    private val endDate = today().plusDays(30)

    private lateinit var monitor: DriverManagerDataSource
    private lateinit var env: ExistingSaleTestEnv

    @BeforeAll
    fun setUp() {
        monitor = dataSource("$connectionName-monitor")
        BookingTestEnv.migratePostgres(monitor)
        env = ExistingSaleTestEnv(dataSource(connectionName))
        env.redis.mode = Mode.DOWN
    }

    @AfterAll
    fun tearDown() {
        pool.shutdownNow()
        env.close()
    }

    @Test
    fun `판매분이 먼저 정류장을 잠그면 기다리던 파트너 신청은 R0016이고 부킹은 저장되지 않는다`() {
        val stop = env.stop()

        val (sale, partner) = queueOnSlot(stop, { importOne(stop) }, { env.applyPartner(stop, today()) })

        assertThat((sale.getOrThrow() as ExistingSaleRowResult).let { it.outcome to it.hasActiveBooking })
            .isEqualTo(ExistingSaleOutcome.CREATED to false)
        assertThat((partner.getOrThrow() as PartnerBookingItem).let { it.success to it.errorCode })
            .isEqualTo(false to ReservationResult.STOP_ALREADY_BOOKED.code)
        assertThat(env.bookingStatusesOn(stop)).isEmpty()
    }

    @Test
    fun `파트너 신청이 먼저 정류장을 잠그면 기다리던 판매분도 들어가고 hasActiveBooking이 참이다`() {
        val stop = env.stop()

        val (partner, sale) = queueOnSlot(stop, { env.applyPartner(stop, today().plusDays(10)) }, { importOne(stop) })

        val booked = partner.getOrThrow() as PartnerBookingItem
        assertThat(booked.success).describedAs(booked.errorCode).isTrue()
        assertThat((sale.getOrThrow() as ExistingSaleRowResult).let { it.outcome to it.hasActiveBooking })
            .isEqualTo(ExistingSaleOutcome.CREATED to true)
        assertThat(env.bookingStatusesOn(stop)).containsExactly(ReservationStatus.PENDING)
        assertThat(env.contractsOn(stop).map { it.origin }).containsExactly(ContractOrigin.EXISTING_SALE)
    }

    @Test
    fun `판매분이 먼저 정류장을 잠그면 기다리던 회원 예약은 R0008이고 예약은 저장되지 않는다`() {
        val stop = env.stop()

        val (sale, member) = queueOnSlot(stop, { importOne(stop) }, { env.reserve(stop, today().plusDays(5)) })

        assertThat((sale.getOrThrow() as ExistingSaleRowResult).let { it.outcome to it.hasActiveBooking })
            .isEqualTo(ExistingSaleOutcome.CREATED to false)
        assertThat((member.getOrThrow() as CreateReservationResponse.Item).let { it.success to it.errorCode })
            .isEqualTo(false to ReservationResult.STOP_UNDER_CONTRACT.code)
        assertThat(env.bookingStatusesOn(stop)).isEmpty()
    }

    @Test
    fun `회원 예약이 먼저 정류장을 잠그면 기다리던 판매분도 들어가고 hasActiveBooking이 참이다`() {
        val stop = env.stop()

        val (member, sale) = queueOnSlot(stop, { env.reserve(stop, today().plusDays(5)) }, { importOne(stop) })

        val reserved = member.getOrThrow() as CreateReservationResponse.Item
        assertThat(reserved.success).describedAs(reserved.errorCode).isTrue()
        assertThat((sale.getOrThrow() as ExistingSaleRowResult).let { it.outcome to it.hasActiveBooking })
            .isEqualTo(ExistingSaleOutcome.CREATED to true)
        assertThat(env.bookingStatusesOn(stop)).containsExactly(ReservationStatus.PENDING)
    }

    @Test
    fun `판매분이 먼저 정류장을 잠그면 기다리던 겹치는 일반 계약은 C0004로 실패한다`() {
        val stop = env.stop()

        val (sale, normal) = queueOnSlot(stop, { importOne(stop) }, { normalContract(stop) })

        assertThat((sale.getOrThrow() as ExistingSaleRowResult).outcome).isEqualTo(ExistingSaleOutcome.CREATED)
        assertThat((normal.exceptionOrNull() as? BusinessException)?.result).isEqualTo(ContractResult.CONTRACT_PERIOD_OVERLAP)
        assertThat(env.contractsOn(stop).map { it.origin }).containsExactly(ContractOrigin.EXISTING_SALE)
    }

    @Test
    fun `겹치는 일반 계약이 먼저 정류장을 잠그면 기다리던 판매분은 ALREADY_SOLD다`() {
        val stop = env.stop()

        val (normal, sale) = queueOnSlot(stop, { normalContract(stop) }, { importOne(stop) })

        assertThat(normal.exceptionOrNull()).isNull()
        assertThat((sale.getOrThrow() as ExistingSaleRowResult).let { it.outcome to it.contractId })
            .isEqualTo(ExistingSaleOutcome.ALREADY_SOLD to null)
        assertThat(env.contractsOn(stop).map { it.origin }).containsExactly(ContractOrigin.NORMAL)
    }

    private fun importOne(stop: StopInfo): ExistingSaleRowResult = env.existingSales.importAll(listOf(env.row(stop, endDate))).single()

    private fun normalContract(stop: StopInfo) = env.contracts.createContract(
        env.contractRequest(stop, today().plusDays(1), today().plusDays(10)),
    )

    private fun dataSource(applicationName: String) = DriverManagerDataSource(
        System.getenv("RESERVATION_IT_JDBC_URL"),
        System.getenv("RESERVATION_IT_DB_USER") ?: "postgres",
        System.getenv("RESERVATION_IT_DB_PASSWORD") ?: "it",
    ).apply { connectionProperties = Properties().apply { setProperty("ApplicationName", applicationName) } }

    private fun slotKey(stop: StopInfo): String = BookingLockKey.slot(stop.id, StopSlot.DEFAULT_NO)

    private fun submit(task: () -> Any): Future<Result<Any>> = pool.submit(Callable { runCatching(task) })

    /** DB 잠금을 기다리는 연결이 [count]개가 될 때까지 기다린다. 아무도 기다리지 않으면 실패한다 */
    private fun awaitLockWaiters(count: Int) {
        await("DB 잠금을 기다리는 연결 ${count}개").atMost(Duration.ofSeconds(10)).pollInterval(Duration.ofMillis(20)).until {
            monitor.connection.use { connection ->
                connection.prepareStatement(
                    "SELECT count(*) FROM pg_stat_activity WHERE application_name = ? AND wait_event_type = 'Lock'",
                ).use { statement ->
                    statement.setString(1, connectionName)
                    statement.executeQuery().use { it.next() && it.getInt(1) >= count }
                }
            }
        }
    }

    /** 정류장 잠금을 쥔 채 작업을 차례로 줄 세우고, 모두 기다리기 시작하면 놓는다. 먼저 넘긴 작업이 먼저 잠금을 얻는다 */
    private fun queueOnSlot(
        stop: StopInfo,
        first: () -> Any,
        second: () -> Any,
    ): Pair<Result<Any>, Result<Any>> {
        env.lockPreparer.prepare(slotKey(stop))
        val futures = env.tx {
            env.locks.lock(slotKey(stop))
            listOf(first, second).mapIndexed { index, task -> submit(task).also { awaitLockWaiters(index + 1) } }
        }

        return futures[0].get(40, TimeUnit.SECONDS) to futures[1].get(40, TimeUnit.SECONDS)
    }
}
