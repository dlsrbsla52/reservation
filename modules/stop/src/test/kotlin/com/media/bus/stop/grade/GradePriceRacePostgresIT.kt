package com.media.bus.stop.grade

import com.media.bus.common.exceptions.BusinessException
import com.media.bus.stop.grade.dto.GradePriceView
import com.media.bus.stop.grade.entity.GradePriceTable
import com.media.bus.stop.grade.entity.enums.SalesGrade
import com.media.bus.stop.grade.repository.GradePriceRepository
import com.media.bus.stop.grade.repository.GradeTableRepository
import com.media.bus.stop.grade.repository.ManagedStopRepository
import com.media.bus.stop.grade.service.GradePriceService
import com.media.bus.stop.repository.StopPriceRepository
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
import java.math.BigDecimal
import java.sql.Connection
import java.sql.DriverManager
import java.sql.SQLException
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.*
import java.util.concurrent.Callable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** 같은 등급과 시작일의 단가를 동시에 등록하면 하나만 저장되고 나머지는 S0028(409)인지 실제 PostgreSQL로 확인한다(기본 비활성). 테스트 DB(stop_grade_price_race_it)를 지우고 다시 만든다. 금액은 지어낸 값이다 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@EnabledIfEnvironmentVariable(named = "STOP_IT_JDBC_URL", matches = ".+")
@DisplayName("등급별 단가 동시 등록 PostgreSQL 검증")
class GradePriceRacePostgresIT {

    private val adminUrl: String = System.getenv("STOP_IT_JDBC_URL")
    private val user: String = System.getenv("STOP_IT_DB_USER") ?: "postgres"
    private val password: String = System.getenv("STOP_IT_DB_PASSWORD") ?: "it"
    private val adminId = UUID.randomUUID()
    private val clock = Clock.fixed(Instant.parse("2030-03-15T03:00:00Z"), ZoneOffset.UTC)

    private val service =
        GradePriceService(GradePriceRepository(), StopPriceRepository(), ManagedStopRepository(), GradeTableRepository(), clock)
    private lateinit var db: Database

    @BeforeAll
    fun setUp() {
        connect(adminUrl).use {
            it.update("DROP DATABASE IF EXISTS stop_grade_price_race_it WITH (FORCE)")
            it.update("CREATE DATABASE stop_grade_price_race_it")
        }
        val url = adminUrl.substringBeforeLast('/') + "/stop_grade_price_race_it"
        connect(url).use { connection ->
            val database = DatabaseFactory.getInstance().findCorrectDatabaseImplementation(JdbcConnection(connection))
            Liquibase("db/changelog/stop/db.changelog-master.xml", ClassLoaderResourceAccessor(), database).update("")
        }
        db = Database.connect(url = url, driver = "org.postgresql.Driver", user = user, password = password)
    }

    @Test
    fun `같은 등급과 시작일을 동시에 등록하면 하나만 저장되고 나머지는 모두 409 S0028이다`() {
        repeat(ROUNDS) { round ->
            tx { GradePriceTable.deleteAll() }
            val effectiveFrom = FIRST_DATE.plusDays(round.toLong())
            val prices = (1..CONCURRENCY).map { BigDecimal(1_000_000 + round * 10_000 + it) }

            val outcomes = createTogether(SalesGrade.SA, effectiveFrom, prices)

            val described = outcomes.map(::describe)
            assertThat(described).describedAs("${round + 1}회차").filteredOn { it == SUCCESS }.hasSize(1)
            assertThat(described).describedAs("${round + 1}회차").filteredOn { it != SUCCESS }.hasSize(CONCURRENCY - 1).containsOnly("S0028")
            assertThat(outcomes.mapNotNull { (it.exceptionOrNull() as? BusinessException)?.httpStatus }).containsOnly(HttpStatus.CONFLICT)
            val winner = prices[outcomes.indexOfFirst { it.isSuccess }]
            assertThat(savedRows()).describedAs("${round + 1}회차").singleElement().satisfies({ row ->
                assertThat(row.first to row.second).isEqualTo(SalesGrade.SA to effectiveFrom)
                assertThat(row.third).isEqualByComparingTo(winner)
            })
        }
    }

    /** 모든 등록의 트랜잭션을 연 뒤 함께 등록한다. 먼저 끝난 등록은 다른 등록이 모두 끝나거나 OVERLAP_SECONDS가 지날 때까지 커밋하지 않는다 */
    private fun createTogether(
        grade: SalesGrade,
        effectiveFrom: LocalDate,
        prices: List<BigDecimal>,
    ): List<Result<GradePriceView>> {
        val ready = CountDownLatch(prices.size)
        val othersFinished = CountDownLatch(prices.size - 1)
        val pool = Executors.newFixedThreadPool(prices.size)

        return try {
            prices.map { price ->
                pool.submit(
                    Callable {
                        runCatching {
                            tx {
                                maxAttempts = 1
                                exec("SELECT 1")
                                ready.countDown()
                                ready.await(TIMEOUT_SECONDS, TimeUnit.SECONDS)
                                service.create(grade, effectiveFrom, price, adminId).also {
                                    othersFinished.await(OVERLAP_SECONDS, TimeUnit.SECONDS)
                                }
                            }
                        }.also { othersFinished.countDown() }
                    },
                )
            }.map { it.get(TIMEOUT_SECONDS, TimeUnit.SECONDS) }
        } finally {
            pool.shutdownNow()
        }
    }

    private fun describe(outcome: Result<GradePriceView>): String {
        val error = outcome.exceptionOrNull() ?: return SUCCESS

        return (error as? BusinessException)?.result?.code ?: "${error.javaClass.simpleName}(sqlState=${sqlStateOf(error)})"
    }

    private fun sqlStateOf(error: Throwable): String? =
        generateSequence(error) { it.cause }.filterIsInstance<SQLException>().firstNotNullOfOrNull { it.sqlState }

    private fun savedRows(): List<Triple<SalesGrade, LocalDate, BigDecimal>> = tx {
        GradePriceTable.selectAll().map {
            Triple(it[GradePriceTable.grade], it[GradePriceTable.effectiveFrom], it[GradePriceTable.monthlyPrice])
        }
    }

    private fun <T> tx(block: JdbcTransaction.() -> T): T = transaction(db) { block() }

    private fun connect(url: String): Connection = DriverManager.getConnection(url, user, password)

    private fun Connection.update(sql: String) {
        createStatement().use { it.execute(sql) }
    }

    private companion object {

        const val SUCCESS = "성공"
        const val ROUNDS = 5
        const val CONCURRENCY = 4
        const val OVERLAP_SECONDS = 2L
        const val TIMEOUT_SECONDS = 60L
        val FIRST_DATE: LocalDate = LocalDate.of(2030, 4, 1)
    }
}
