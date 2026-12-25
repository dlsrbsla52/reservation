package com.media.bus.stop.service

import com.media.bus.common.test.PostgresTestDatabase
import com.media.bus.stop.dto.external.PublicApiStop
import com.media.bus.stop.dto.response.StopBulkRegisterResult
import com.media.bus.stop.entity.StopEntity
import com.media.bus.stop.entity.StopTable
import com.media.bus.stop.entity.StopUpdateHistoryTable
import org.assertj.core.api.Assertions.assertThat
import org.awaitility.Awaitility
import org.jetbrains.exposed.v1.dao.flushCache
import org.jetbrains.exposed.v1.jdbc.deleteAll
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.springframework.jdbc.datasource.DriverManagerDataSource
import java.time.Duration
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** 적재가 정류소를 조회한 뒤 저장하기 전에 다른 트랜잭션이 같은 정류소를 커밋해도 성공하는지 실제 PostgreSQL로 확인한다(기본 비활성) */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@DisplayName("공공 API 정류소 일괄 등록 동시 저장 PostgreSQL 검증")
class StopBulkRegisterRacePostgresIT {

    private lateinit var postgres: PostgresTestDatabase
    private lateinit var dataSource: DriverManagerDataSource
    private lateinit var env: StopBulkTestEnv

    @BeforeAll
    fun setUp() {
        postgres = PostgresTestDatabase.create("STOP", "stop_bulk_register_race_it", "db/changelog/stop/db.changelog-master.xml")
        dataSource = DriverManagerDataSource(postgres.url, postgres.user, postgres.password)
        env = StopBulkTestEnv(dataSource)
    }

    @AfterAll
    fun tearDown() {
        if (::env.isInitialized) env.close()
        if (::postgres.isInitialized) postgres.close()
    }

    @BeforeEach
    fun clear() {
        env.tx {
            StopUpdateHistoryTable.deleteAll()
            StopTable.deleteAll()
        }
    }

    @Test
    fun `저장하는 사이 같은 값의 정류소가 커밋되면 다시 저장해 변경 없음으로 센다`() {
        val result = registerWhileSaving(bulkStop(2))

        assertThat(result).isEqualTo(StopBulkRegisterResult(savedCount = 1, updatedCount = 0, skippedCount = 1, failedCount = 0, totalCount = 2))
        assertThat(savedNames()).containsExactly(bulkStopNo(1) to "테스트 정류장", bulkStopNo(2) to "테스트 정류장")
        assertThat(historyCount()).isZero()
    }

    @Test
    fun `저장하는 사이 이름이 다른 같은 정류소가 커밋되면 다시 저장해 갱신으로 센다`() {
        val result = registerWhileSaving(bulkStop(2, "먼저 넣은 정류장"))

        assertThat(result).isEqualTo(StopBulkRegisterResult(savedCount = 1, updatedCount = 1, skippedCount = 0, failedCount = 0, totalCount = 2))
        assertThat(savedNames()).containsExactly(bulkStopNo(1) to "테스트 정류장", bulkStopNo(2) to "테스트 정류장")
        assertThat(historyCount()).isEqualTo(1)
    }

    /** 다른 트랜잭션이 [stop]을 넣고 커밋하지 않은 동안 정류소 1·2를 적재한다. 적재의 저장이 그 행을 기다리는 것을 본 뒤 커밋한다 */
    private fun registerWhileSaving(stop: PublicApiStop): StopBulkRegisterResult {
        env.stubApi(2, listOf(2), listOf(bulkRow(1), bulkRow(2)))

        return Executors.newSingleThreadExecutor().use { pool ->
            val registering = env.tx {
                StopEntity.createFromPublicApi(stop)
                flushCache()
                pool.submit(Callable { env.service.registerAllFromPublicApi() }).also { awaitLockWaiter() }
            }

            registering.get(30, TimeUnit.SECONDS)
        }
    }

    /** DB 잠금을 기다리는 연결이 보일 때까지 기다린다. 10초 안에 보이지 않으면 실패한다 */
    private fun awaitLockWaiter() {
        Awaitility.await("DB 잠금을 기다리는 적재").atMost(Duration.ofSeconds(10)).pollInterval(Duration.ofMillis(20)).until { lockWaiters() > 0 }
    }

    private fun lockWaiters(): Int = dataSource.connection.use { connection ->
        connection.createStatement().use { statement ->
            statement.executeQuery(LOCK_WAIT_COUNT).use { if (it.next()) it.getInt(1) else 0 }
        }
    }

    private fun savedNames(): List<Pair<String, String>> = env.tx {
        StopTable.selectAll().map { it[StopTable.stopId] to it[StopTable.stopName] }.sortedBy { it.first }
    }

    private fun historyCount(): Long = env.tx { StopUpdateHistoryTable.selectAll().count() }

    private companion object {

        const val LOCK_WAIT_COUNT = "SELECT count(*) FROM pg_stat_activity WHERE wait_event_type = 'Lock' AND datname = current_database()"
    }
}
