package com.media.bus.stop.grade

import com.media.bus.common.exceptions.BusinessException
import com.media.bus.stop.dto.request.SimpleStopCreateRequest
import com.media.bus.stop.entity.StopEntity
import com.media.bus.stop.entity.StopTable
import com.media.bus.stop.entity.enums.StopType
import com.media.bus.stop.grade.dto.GradeActivateResult
import com.media.bus.stop.grade.dto.GradeTableRow
import com.media.bus.stop.grade.entity.GradeTableTable
import com.media.bus.stop.grade.entity.ManagedStopTable
import com.media.bus.stop.grade.entity.StopGradeTable
import com.media.bus.stop.grade.entity.enums.GradeTableStatus
import com.media.bus.stop.grade.repository.GradeTableRepository
import com.media.bus.stop.grade.repository.ManagedStopRepository
import com.media.bus.stop.grade.service.StopGradeService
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
import java.time.LocalDate
import java.util.*
import java.util.concurrent.Callable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** 준비 중인 두 등급표를 동시에 적용할 때 하나만 적용 중이 되고 늦은 쪽은 S0025(409)로 준비 중 그대로인지 실제 PostgreSQL로 확인한다(기본 비활성). 테스트 DB(stop_grade_race_it)를 지우고 다시 만든다 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@EnabledIfEnvironmentVariable(named = "STOP_IT_JDBC_URL", matches = ".+")
@DisplayName("등급표 동시 적용 PostgreSQL 검증")
class StopGradeActivationRacePostgresIT {

    private val adminUrl: String = System.getenv("STOP_IT_JDBC_URL")
    private val user: String = System.getenv("STOP_IT_DB_USER") ?: "postgres"
    private val password: String = System.getenv("STOP_IT_DB_PASSWORD") ?: "it"
    private val adminId = UUID.randomUUID()

    private val gradeService = StopGradeService(GradeTableRepository(), ManagedStopRepository(), StopRepository())
    private lateinit var db: Database

    @BeforeAll
    fun setUp() {
        connect(adminUrl).use {
            it.update("DROP DATABASE IF EXISTS stop_grade_race_it WITH (FORCE)")
            it.update("CREATE DATABASE stop_grade_race_it")
        }
        val url = adminUrl.substringBeforeLast('/') + "/stop_grade_race_it"
        connect(url).use { connection ->
            val database = DatabaseFactory.getInstance().findCorrectDatabaseImplementation(JdbcConnection(connection))
            Liquibase("db/changelog/stop/db.changelog-master.xml", ClassLoaderResourceAccessor(), database).update("")
        }
        db = Database.connect(url = url, driver = "org.postgresql.Driver", user = user, password = password)
    }

    @Test
    fun `적용 중인 등급표가 있을 때 준비 중인 두 등급표를 동시에 적용하면 하나만 적용 중이 되고 다른 하나는 S0025로 준비 중 그대로다`() {
        repeat(ROUNDS) { round ->
            clear()
            val previous = draft(round * 10 + 9)
            tx { gradeService.activate(previous, adminId) }
            val drafts = listOf(draft(round * 10 + 1), draft(round * 10 + 2))

            val outcomes = activateTogether(drafts)

            assertThat(outcomes.map(::describe)).describedAs("${round + 1}회차").containsExactlyInAnyOrder(SUCCESS, "S0025")
            assertThat(rejections(outcomes).map { it.result.httpStatus() }).containsOnly(HttpStatus.CONFLICT)
            val winner = drafts[outcomes.indexOfFirst { it.isSuccess }]
            val loser = drafts.single { it != winner }
            assertThat(statuses()).describedAs("${round + 1}회차").containsExactlyInAnyOrderEntriesOf(
                mapOf(previous to GradeTableStatus.RETIRED, winner to GradeTableStatus.CURRENT, loser to GradeTableStatus.DRAFT),
            )
        }
    }

    @Test
    fun `적용 중인 등급표가 없을 때 두 등급표를 동시에 적용해도 지금처럼 하나만 적용 중이 되고 다른 하나는 S0025로 준비 중 그대로다`() {
        repeat(ROUNDS) { round ->
            clear()
            val drafts = listOf(draft(round * 10 + 1), draft(round * 10 + 2))

            val outcomes = activateTogether(drafts)

            assertThat(outcomes.map(::describe)).describedAs("${round + 1}회차").containsExactlyInAnyOrder(SUCCESS, "S0025")
            assertThat(rejections(outcomes).map { it.result.httpStatus() }).containsOnly(HttpStatus.CONFLICT)
            val winner = drafts[outcomes.indexOfFirst { it.isSuccess }]
            val loser = drafts.single { it != winner }
            assertThat(statuses()).describedAs("${round + 1}회차").containsExactlyInAnyOrderEntriesOf(
                mapOf(winner to GradeTableStatus.CURRENT, loser to GradeTableStatus.DRAFT),
            )
        }
    }

    /** 두 적용의 트랜잭션을 연 뒤 함께 적용한다. 먼저 끝난 적용은 다른 적용이 끝나거나 OVERLAP_SECONDS가 지날 때까지 커밋하지 않는다 */
    private fun activateTogether(tables: List<UUID>): List<Result<GradeActivateResult>> {
        val ready = CountDownLatch(tables.size)
        val othersFinished = CountDownLatch(tables.size - 1)
        val pool = Executors.newFixedThreadPool(tables.size)

        return try {
            tables.map { table ->
                pool.submit(
                    Callable {
                        runCatching {
                            tx {
                                maxAttempts = 1
                                exec("SELECT 1")
                                ready.countDown()
                                ready.await(TIMEOUT_SECONDS, TimeUnit.SECONDS)
                                gradeService.activate(table, adminId).also { othersFinished.await(OVERLAP_SECONDS, TimeUnit.SECONDS) }
                            }
                        }.also { othersFinished.countDown() }
                    },
                )
            }.map { it.get(TIMEOUT_SECONDS, TimeUnit.SECONDS) }
        } finally {
            pool.shutdownNow()
        }
    }

    private fun describe(outcome: Result<GradeActivateResult>): String {
        val error = outcome.exceptionOrNull() ?: return SUCCESS

        return (error as? BusinessException)?.result?.code ?: "${error.javaClass.simpleName}(sqlState=${sqlStateOf(error)})"
    }

    private fun rejections(outcomes: List<Result<GradeActivateResult>>): List<BusinessException> =
        outcomes.mapNotNull { it.exceptionOrNull() as? BusinessException }

    private fun sqlStateOf(error: Throwable): String? =
        generateSequence(error) { it.cause }.filterIsInstance<SQLException>().firstNotNullOfOrNull { it.sqlState }

    /** 정류장 하나를 담은 준비 중 등급표를 만든다 */
    private fun draft(number: Int): UUID {
        tx {
            val request = SimpleStopCreateRequest(standardId(number), "테스트 정류장 $number", "127.0", "37.5", arsNo(number), StopType.UNCLASSIFIED)
            StopEntity.createFromRequest(request, adminId)
        }
        val table = tx { gradeService.create(BASE_DATE, 1, null, adminId).id }
        tx { gradeService.appendRows(table, listOf(GradeTableRow(1, standardId(number), arsNo(number), "테스트 정류장 $number", "A"))) }

        return table
    }

    private fun statuses(): Map<UUID, GradeTableStatus> = tx {
        GradeTableTable.selectAll().associate { it[GradeTableTable.id].value to it[GradeTableTable.status] }
    }

    private fun clear() = tx {
        StopGradeTable.deleteAll()
        ManagedStopTable.deleteAll()
        GradeTableTable.deleteAll()
        StopTable.deleteAll()
    }

    private fun standardId(number: Int): String = "%09d".format(900_000_000 + number)

    private fun arsNo(number: Int): String = "%05d".format(90_000 + number)

    private fun <T> tx(block: JdbcTransaction.() -> T): T = transaction(db) { block() }

    private fun connect(url: String): Connection = DriverManager.getConnection(url, user, password)

    private fun Connection.update(sql: String) {
        createStatement().use { it.execute(sql) }
    }

    private companion object {

        const val SUCCESS = "성공"
        const val ROUNDS = 3
        const val OVERLAP_SECONDS = 2L
        const val TIMEOUT_SECONDS = 60L
        val BASE_DATE: LocalDate = LocalDate.of(2026, 12, 1)
    }
}
