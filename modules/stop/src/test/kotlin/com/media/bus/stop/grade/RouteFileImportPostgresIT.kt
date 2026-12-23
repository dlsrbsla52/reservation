package com.media.bus.stop.grade

import com.media.bus.common.exceptions.BusinessException
import com.media.bus.stop.entity.StopTable
import com.media.bus.stop.grade.dto.RouteFileImportResult
import com.media.bus.stop.grade.dto.RouteFileStopRow
import com.media.bus.stop.grade.entity.GradeTableTable
import com.media.bus.stop.grade.entity.ManagedStopTable
import com.media.bus.stop.grade.entity.StopGradeTable
import com.media.bus.stop.grade.service.RouteFileImportService
import com.media.bus.stop.repository.StopRepository
import liquibase.Liquibase
import liquibase.database.DatabaseFactory
import liquibase.database.jvm.JdbcConnection
import liquibase.resource.ClassLoaderResourceAccessor
import org.assertj.core.api.Assertions.assertThat
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.JdbcTransaction
import org.jetbrains.exposed.v1.jdbc.deleteAll
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable
import org.springframework.http.HttpStatus
import java.sql.Connection
import java.sql.DriverManager
import java.sql.SQLException
import java.util.*
import java.util.concurrent.Callable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** 겹치는 노선정류소 묶음을 동시에 올릴 때 늦은 요청이 500이 아니라 S0027(409)로 끝나는지 실제 PostgreSQL로 확인한다(기본 비활성). 테스트 DB(stop_route_import_it)를 지우고 다시 만든다 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@EnabledIfEnvironmentVariable(named = "STOP_IT_JDBC_URL", matches = ".+")
@DisplayName("노선정류소 동시 올리기 PostgreSQL 검증")
class RouteFileImportPostgresIT {

    private val adminUrl: String = System.getenv("STOP_IT_JDBC_URL")
    private val user: String = System.getenv("STOP_IT_DB_USER") ?: "postgres"
    private val password: String = System.getenv("STOP_IT_DB_PASSWORD") ?: "it"
    private val adminId = UUID.randomUUID()

    private val importService = RouteFileImportService(StopRepository())
    private lateinit var db: Database

    @BeforeAll
    fun setUp() {
        connect(adminUrl).use {
            it.update("DROP DATABASE IF EXISTS stop_route_import_it WITH (FORCE)")
            it.update("CREATE DATABASE stop_route_import_it")
        }
        val url = adminUrl.substringBeforeLast('/') + "/stop_route_import_it"
        connect(url).use { connection ->
            val database = DatabaseFactory.getInstance().findCorrectDatabaseImplementation(JdbcConnection(connection))
            Liquibase("db/changelog/stop/db.changelog-master.xml", ClassLoaderResourceAccessor(), database).update("")
        }
        db = Database.connect(url = url, driver = "org.postgresql.Driver", user = user, password = password)
    }

    @Test
    fun `같은 묶음을 동시에 올리면 하나만 성공하고 나머지는 S0027이며 다시 올리면 0건 추가로 끝난다`() {
        repeat(ROUNDS) { round ->
            clear()
            val rows = (1..ROW_COUNT).map { fileRow(round * 1_000 + it) }

            val outcomes = importTogether(List(REQUESTS) { rows })

            assertThat(outcomes.map(::describe)).describedAs("${round + 1}회차").containsExactlyInAnyOrderElementsOf(expectedOutcomes())
            assertThat(rejections(outcomes).map { it.result.httpStatus() }).containsOnly(HttpStatus.CONFLICT)
            assertThat(outcomes.single { it.isSuccess }.getOrThrow().insertedCount).isEqualTo(ROW_COUNT)
            assertThat(storedStopIds()).containsExactlyInAnyOrderElementsOf(rows.mapNotNull { it.stopId })

            val retried = tx { importService.importStops(rows, adminId) }

            assertThat(retried.insertedCount to retried.existingCount).isEqualTo(0 to ROW_COUNT)
            assertThat(storedStopIds()).hasSize(ROW_COUNT)
        }
    }

    @Test
    fun `일부가 겹치는 묶음을 동시에 올리면 하나만 성공하고 나머지는 S0027이며 다시 올리면 남은 정류장만 들어간다`() {
        repeat(ROUNDS) { round ->
            clear()
            val base = round * 1_000
            val shared = (1..SHARED_COUNT).map { fileRow(base + it) }
            val batches = List(REQUESTS) { request -> shared + (1..OWN_COUNT).map { fileRow(base + 100 * (request + 1) + it) } }

            val outcomes = importTogether(batches)

            assertThat(outcomes.map(::describe)).describedAs("${round + 1}회차").containsExactlyInAnyOrderElementsOf(expectedOutcomes())
            val winner = outcomes.indexOfFirst { it.isSuccess }
            assertThat(outcomes[winner].getOrThrow().insertedCount).isEqualTo(SHARED_COUNT + OWN_COUNT)
            assertThat(storedStopIds()).containsExactlyInAnyOrderElementsOf(batches[winner].mapNotNull { it.stopId })

            val retried = batches.filterIndexed { index, _ -> index != winner }.map { rows -> tx { importService.importStops(rows, adminId) } }

            assertThat(retried.map { it.insertedCount to it.existingCount }).containsOnly(OWN_COUNT to SHARED_COUNT)
            assertThat(storedStopIds()).containsExactlyInAnyOrderElementsOf(batches.flatten().mapNotNull { it.stopId }.distinct())
        }
    }

    /** 모든 요청의 트랜잭션을 연 뒤 함께 올린다. 먼저 끝난 요청은 다른 요청이 끝나거나 OVERLAP_SECONDS가 지날 때까지 커밋하지 않는다 */
    private fun importTogether(batches: List<List<RouteFileStopRow>>): List<Result<RouteFileImportResult>> {
        val ready = CountDownLatch(batches.size)
        val othersFinished = CountDownLatch(batches.size - 1)
        val pool = Executors.newFixedThreadPool(batches.size)

        return try {
            batches.map { rows ->
                pool.submit(
                    Callable {
                        runCatching {
                            tx {
                                maxAttempts = 1
                                exec("SELECT 1")
                                ready.countDown()
                                ready.await(TIMEOUT_SECONDS, TimeUnit.SECONDS)
                                importService.importStops(rows, adminId).also { othersFinished.await(OVERLAP_SECONDS, TimeUnit.SECONDS) }
                            }
                        }.also { othersFinished.countDown() }
                    },
                )
            }.map { it.get(TIMEOUT_SECONDS, TimeUnit.SECONDS) }
        } finally {
            pool.shutdownNow()
        }
    }

    private fun expectedOutcomes(): List<String> = listOf(SUCCESS) + List(REQUESTS - 1) { "S0027" }

    private fun describe(outcome: Result<RouteFileImportResult>): String {
        val error = outcome.exceptionOrNull() ?: return SUCCESS

        return (error as? BusinessException)?.result?.code ?: "${error.javaClass.simpleName}(sqlState=${sqlStateOf(error)})"
    }

    private fun rejections(outcomes: List<Result<RouteFileImportResult>>): List<BusinessException> =
        outcomes.mapNotNull { it.exceptionOrNull() as? BusinessException }

    private fun sqlStateOf(error: Throwable): String? =
        generateSequence(error) { it.cause }.filterIsInstance<SQLException>().firstNotNullOfOrNull { it.sqlState }

    private fun clear() = tx {
        StopGradeTable.deleteAll()
        ManagedStopTable.deleteAll()
        GradeTableTable.deleteAll()
        StopTable.deleteAll()
    }

    private fun storedStopIds(): List<String> = tx { StopTable.selectAll().map { it[StopTable.stopId] } }

    private fun fileRow(number: Int) = RouteFileStopRow(standardId(number), arsNo(number), "테스트 정류장 $number", "127.0", "37.5")

    private fun standardId(number: Int): String = "%09d".format(900_000_000 + number)

    private fun arsNo(number: Int): String = "%05d".format(90_000 + number % 10_000)

    private fun <T> tx(block: JdbcTransaction.() -> T): T = transaction(db) { block() }

    private fun connect(url: String): Connection = DriverManager.getConnection(url, user, password)

    private fun Connection.update(sql: String) {
        createStatement().use { it.execute(sql) }
    }

    private companion object {

        const val SUCCESS = "성공"
        const val ROUNDS = 3
        const val REQUESTS = 3
        const val ROW_COUNT = 20
        const val SHARED_COUNT = 10
        const val OWN_COUNT = 3
        const val OVERLAP_SECONDS = 2L
        const val TIMEOUT_SECONDS = 60L
    }
}
