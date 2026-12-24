package com.media.bus.stop.service

import com.media.bus.common.exceptions.BusinessException
import com.media.bus.common.test.PostgresTestDatabase
import com.media.bus.stop.dto.request.SimpleStopCreateRequest
import com.media.bus.stop.entity.StopPriceHistoryTable
import com.media.bus.stop.entity.StopPriceTable
import com.media.bus.stop.entity.StopTable
import com.media.bus.stop.entity.enums.StopPriceChangeType
import com.media.bus.stop.entity.enums.StopType
import com.media.bus.stop.guard.StopCommandGuard
import com.media.bus.stop.guard.StopPriceCommandGuard
import com.media.bus.stop.repository.StopPriceRepository
import com.media.bus.stop.repository.StopRepository
import org.assertj.core.api.Assertions.assertThat
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.JdbcTransaction
import org.jetbrains.exposed.v1.jdbc.deleteAll
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.springframework.http.HttpStatus
import java.math.BigDecimal
import java.sql.SQLException
import java.util.*
import java.util.concurrent.Callable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** 정류장 단가와 수기 등록이 동시에 겹칠 때의 결과와 이력을 실제 PostgreSQL로 확인한다(기본 비활성). 테스트 DB(stop_price_race_it)를 지우고 다시 만든다. 금액은 지어낸 값이다 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@DisplayName("정류장 단가 동시 변경 PostgreSQL 검증")
class StopPriceRacePostgresIT {

    private val adminId = UUID.randomUUID()
    private val priceService = StopPriceService(StopPriceRepository(), StopPriceCommandGuard(StopRepository(), StopPriceRepository()))
    private val stopService = StopService(StopRepository(), StopPriceRepository(), StopCommandGuard(StopRepository()))
    private lateinit var db: Database

    @BeforeAll
    fun setUp() {
        val postgres = PostgresTestDatabase.create("STOP", "stop_price_race_it", "db/changelog/stop/db.changelog-master.xml")
        db = Database.connect(url = postgres.url, driver = "org.postgresql.Driver", user = postgres.user, password = postgres.password)
    }

    @BeforeEach
    fun clear() {
        tx {
            StopPriceHistoryTable.deleteAll()
            StopPriceTable.deleteAll()
            StopTable.deleteAll()
        }
    }

    @Test
    fun `같은 정류소의 단가를 동시에 등록하면 하나만 저장되고 나머지는 모두 409 S0007이다`() {
        repeat(ROUNDS) { round ->
            val stop = saveStop(round)
            val prices = newPrices(round)

            val outcomes = runTogether(prices.map { price -> { priceService.createPrice(stop, BigDecimal(price), adminId) } })

            assertOnlyOneSucceeds(round, outcomes, "S0007", HttpStatus.CONFLICT)
            val winner = prices[outcomes.indexOfFirst { it.isSuccess }]
            assertThat(savedPrice(stop)).describedAs(roundName(round)).isEqualTo(winner)
            assertThat(histories(stop)).describedAs(roundName(round)).containsExactly(History(StopPriceChangeType.CREATE, null, winner))
        }
    }

    @Test
    fun `같은 정류장 ID를 동시에 수기 등록하면 하나만 저장되고 나머지는 모두 409 S0009이다`() {
        repeat(ROUNDS) { round ->
            val names = (1..CONCURRENCY).map { "더미 정류장 $it" }

            val outcomes = runTogether(names.map { name -> { stopService.createOneStop(adminId, request(round, name)) } })

            assertOnlyOneSucceeds(round, outcomes, "S0009", HttpStatus.CONFLICT)
            assertThat(savedStopNames(round)).describedAs(roundName(round)).containsExactly(names[outcomes.indexOfFirst { it.isSuccess }])
        }
    }

    @Test
    fun `단가를 동시에 서로 다른 값으로 수정하면 모두 성공하고 이력이 처음 값부터 마지막 저장 값까지 끊김 없이 이어진다`() {
        repeat(ROUNDS) { round ->
            val stop = savePricedStop(round)
            val prices = newPrices(round)

            val outcomes = runTogether(prices.map { price -> { priceService.updatePrice(stop, BigDecimal(price), adminId) } })

            assertThat(outcomes.map(::describe)).describedAs(roundName(round)).containsOnly(SUCCESS)
            val updates = histories(stop).filter { it.type == StopPriceChangeType.UPDATE }
            assertThat(updates.map { it.new }).describedAs(roundName(round)).containsExactlyInAnyOrderElementsOf(prices)
            assertThat(updates.map { it.previous }).describedAs(roundName(round)).doesNotHaveDuplicates()
            val chain = chainFrom(INITIAL_PRICE, updates)
            assertThat(chain).describedAs(roundName(round)).hasSize(prices.size + 1)
            assertThat(chain.last()).describedAs(roundName(round)).isEqualTo(savedPrice(stop))
        }
    }

    @Test
    fun `삭제가 끝나기 전에 수정이 들어오면 수정은 STOP_PRICE_NOT_FOUND이고 UPDATE 이력이 없다`() {
        repeat(ROUNDS) { round ->
            val stop = savePricedStop(round)

            val (deleted, updated) = runOverlapped(
                first = { priceService.deletePrice(stop, adminId) },
                second = { priceService.updatePrice(stop, BigDecimal(UPDATED_PRICE), adminId) },
            )

            assertThat(listOf(describe(deleted), describe(updated))).describedAs(roundName(round)).containsExactly(SUCCESS, "S0008")
            assertThat(savedPrice(stop)).describedAs(roundName(round)).isNull()
            assertThat(histories(stop)).describedAs(roundName(round)).containsExactlyInAnyOrder(
                History(StopPriceChangeType.CREATE, null, INITIAL_PRICE),
                History(StopPriceChangeType.DELETE, INITIAL_PRICE, null),
            )
        }
    }

    @Test
    fun `수정이 끝나기 전에 삭제가 들어오면 삭제 이력의 이전 값이 수정된 값이다`() {
        repeat(ROUNDS) { round ->
            val stop = savePricedStop(round)

            val (updated, deleted) = runOverlapped(
                first = { priceService.updatePrice(stop, BigDecimal(UPDATED_PRICE), adminId) },
                second = { priceService.deletePrice(stop, adminId) },
            )

            assertThat(listOf(describe(updated), describe(deleted))).describedAs(roundName(round)).containsExactly(SUCCESS, SUCCESS)
            assertThat(savedPrice(stop)).describedAs(roundName(round)).isNull()
            assertThat(histories(stop)).describedAs(roundName(round)).containsExactlyInAnyOrder(
                History(StopPriceChangeType.CREATE, null, INITIAL_PRICE),
                History(StopPriceChangeType.UPDATE, INITIAL_PRICE, UPDATED_PRICE),
                History(StopPriceChangeType.DELETE, UPDATED_PRICE, null),
            )
        }
    }

    @Test
    fun `단가를 동시에 삭제하면 하나만 성공하고 나머지는 STOP_PRICE_NOT_FOUND이며 DELETE 이력은 한 줄이다`() {
        repeat(ROUNDS) { round ->
            val stop = savePricedStop(round)

            val outcomes = runTogether(List(CONCURRENCY) { { priceService.deletePrice(stop, adminId) } })

            assertOnlyOneSucceeds(round, outcomes, "S0008", HttpStatus.NOT_FOUND)
            assertThat(savedPrice(stop)).describedAs(roundName(round)).isNull()
            assertThat(histories(stop).filter { it.type == StopPriceChangeType.DELETE }).describedAs(roundName(round))
                .containsExactly(History(StopPriceChangeType.DELETE, INITIAL_PRICE, null))
        }
    }

    private data class History(
        val type: StopPriceChangeType,
        val previous: Long?,
        val new: Long?,
    )

    private fun assertOnlyOneSucceeds(
        round: Int,
        outcomes: List<Result<*>>,
        failureCode: String,
        failureStatus: HttpStatus,
    ) {
        val described = outcomes.map(::describe)
        assertThat(described).describedAs(roundName(round)).filteredOn { it == SUCCESS }.hasSize(1)
        assertThat(described).describedAs(roundName(round)).filteredOn { it != SUCCESS }.hasSize(outcomes.size - 1).containsOnly(failureCode)
        assertThat(outcomes.mapNotNull { (it.exceptionOrNull() as? BusinessException)?.httpStatus }).containsOnly(failureStatus)
    }

    /** 모든 트랜잭션을 연 뒤 함께 실행한다. 먼저 끝난 작업은 다른 작업이 모두 끝나거나 OVERLAP_MILLIS가 지날 때까지 커밋하지 않는다 */
    private fun <T> runTogether(actions: List<() -> T>): List<Result<T>> {
        val ready = CountDownLatch(actions.size)
        val othersFinished = CountDownLatch(actions.size - 1)

        return inThreads(
            actions.map { action ->
                {
                    runCatching {
                        tx {
                            maxAttempts = 1
                            exec("SELECT 1")
                            ready.countDown()
                            ready.await(TIMEOUT_SECONDS, TimeUnit.SECONDS)
                            action().also { othersFinished.await(OVERLAP_MILLIS, TimeUnit.MILLISECONDS) }
                        }
                    }.also { othersFinished.countDown() }
                }
            },
        )
    }

    /** first를 실행하고 커밋하기 전에 second를 시작한다. first는 second가 끝나거나 OVERLAP_MILLIS가 지나면 커밋한다 */
    private fun runOverlapped(first: () -> Any?, second: () -> Any?): List<Result<Any?>> {
        val firstDone = CountDownLatch(1)
        val secondFinished = CountDownLatch(1)

        return inThreads(
            listOf(
                {
                    runCatching {
                        tx {
                            maxAttempts = 1
                            first().also {
                                firstDone.countDown()
                                secondFinished.await(OVERLAP_MILLIS, TimeUnit.MILLISECONDS)
                            }
                        }
                    }.also { firstDone.countDown() }
                },
                {
                    runCatching {
                        tx {
                            maxAttempts = 1
                            exec("SELECT 1")
                            firstDone.await(TIMEOUT_SECONDS, TimeUnit.SECONDS)
                            second()
                        }
                    }.also { secondFinished.countDown() }
                },
            ),
        )
    }

    private fun <T> inThreads(tasks: List<() -> T>): List<T> {
        val pool = Executors.newFixedThreadPool(tasks.size)

        return try {
            tasks.map { task -> pool.submit(Callable { task() }) }.map { it.get(TIMEOUT_SECONDS, TimeUnit.SECONDS) }
        } finally {
            pool.shutdownNow()
        }
    }

    private fun describe(outcome: Result<*>): String {
        val error = outcome.exceptionOrNull() ?: return SUCCESS

        return (error as? BusinessException)?.result?.code ?: "${error.javaClass.simpleName}(sqlState=${sqlStateOf(error)})"
    }

    private fun sqlStateOf(error: Throwable): String? =
        generateSequence(error) { it.cause }.filterIsInstance<SQLException>().firstNotNullOfOrNull { it.sqlState }

    /** 처음 값에서 이전 값 → 새 값을 따라간 단가 목록. 이력보다 길어지지 않게 멈춘다 */
    private fun chainFrom(initial: Long, updates: List<History>): List<Long> {
        val nextOf = updates.associate { it.previous to it.new }

        return generateSequence(initial) { nextOf[it] }.take(updates.size + 1).toList()
    }

    private fun newPrices(round: Int): List<Long> = (1..CONCURRENCY).map { 2_000_000L + round * 10_000 + it }

    private fun roundName(round: Int) = "${round + 1}회차"

    private fun standardId(round: Int) = (900_000_000 + round).toString()

    private fun request(round: Int, name: String) =
        SimpleStopCreateRequest(standardId(round), name, "127.0", "37.5", "90001", StopType.CENTER_LANE)

    private fun saveStop(round: Int): UUID = tx {
        stopService.createOneStop(adminId, request(round, "더미 정류장"))
        StopTable.selectAll().single { it[StopTable.stopId] == standardId(round) }[StopTable.id].value
    }

    private fun savePricedStop(round: Int): UUID {
        val stop = saveStop(round)
        tx { priceService.createPrice(stop, BigDecimal(INITIAL_PRICE), adminId) }

        return stop
    }

    private fun savedStopNames(round: Int): List<String> = tx {
        StopTable.selectAll().filter { it[StopTable.stopId] == standardId(round) }.map { it[StopTable.stopName] }
    }

    private fun savedPrice(stop: UUID): Long? = tx {
        StopPriceTable.selectAll().singleOrNull { it[StopPriceTable.stopId] == stop }?.let { it[StopPriceTable.unitPrice].toLong() }
    }

    private fun histories(stop: UUID): List<History> = tx {
        StopPriceHistoryTable.selectAll().filter { it[StopPriceHistoryTable.stopId] == stop }.map {
            History(
                it[StopPriceHistoryTable.changeType],
                it[StopPriceHistoryTable.previousPrice]?.toLong(),
                it[StopPriceHistoryTable.newPrice]?.toLong(),
            )
        }
    }

    private fun <T> tx(block: JdbcTransaction.() -> T): T = transaction(db) { block() }

    private companion object {

        const val SUCCESS = "성공"
        const val ROUNDS = 5
        const val CONCURRENCY = 4
        const val OVERLAP_MILLIS = 500L
        const val TIMEOUT_SECONDS = 60L
        const val INITIAL_PRICE = 1_000_000L
        const val UPDATED_PRICE = 1_500_000L
    }
}
