package com.media.bus.reservation.support

import com.media.bus.common.test.PostgresTestDatabase
import com.media.bus.reservation.reservation.dto.response.StopInfo
import com.media.bus.reservation.slot.BookingLockKey
import com.media.bus.reservation.slot.StopSlot
import org.awaitility.Awaitility
import org.springframework.jdbc.datasource.DriverManagerDataSource
import java.sql.SQLException
import java.time.Duration
import java.util.*
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit

const val SQLSTATE_DEADLOCK = "40P01"

/** IT 클래스 하나가 쓰는 PostgreSQL. [name]으로 시작하는 DB를 새로 만들어 예약 모듈의 changelog를 적용하고 [close]에서 지운다. 환경변수가 없으면 건너뛰므로 `@BeforeAll`에서 만든다 */
class PostgresIt(
    name: String,
) : AutoCloseable {

    private val database = PostgresTestDatabase.create("RESERVATION", name, "db/changelog/reservation/db.changelog-master.xml")
    private val pool = Executors.newCachedThreadPool()

    val connectionName: String = name

    val monitor: DriverManagerDataSource = dataSource("$name-monitor")

    /** ApplicationName을 붙인 연결 */
    fun dataSource(applicationName: String = connectionName): DriverManagerDataSource =
        DriverManagerDataSource(database.url, database.user, database.password)
            .apply { connectionProperties = Properties().apply { setProperty("ApplicationName", applicationName) } }

    override fun close() {
        pool.shutdownNow()
        database.close()
    }

    /** 다른 스레드에서 [task]를 시작한다 */
    fun <T> submit(task: () -> T): Future<Result<T>> = pool.submit(Callable { runCatching(task) })

    /** DB 잠금을 기다리는 이 테스트의 서비스 연결 수 */
    fun lockWaiters(): Int = monitor.connection.use { connection ->
        connection.prepareStatement(
            "SELECT count(*) FROM pg_stat_activity WHERE application_name = ? AND wait_event_type = 'Lock' AND datname = current_database()",
        ).use { statement ->
            statement.setString(1, connectionName)
            statement.executeQuery().use { if (it.next()) it.getInt(1) else 0 }
        }
    }

    /** DB 잠금을 기다리는 연결이 [count]개가 될 때까지 기다린다. 아무도 기다리지 않으면 실패한다 */
    fun awaitLockWaiters(count: Int) = awaitUntil("DB 잠금을 기다리는 연결 ${count}개") { lockWaiters() >= count }

    /** 정류장 잠금을 쥔 채 작업을 차례로 줄 세우고, 모두 기다리기 시작하면 놓는다. 먼저 넘긴 작업이 먼저 잠금을 얻는다 */
    fun queueOnSlot(
        env: BookingTestEnv,
        stop: StopInfo,
        vararg tasks: () -> Any,
    ): List<Result<Any>> {
        env.lockPreparer.prepare(slotKey(stop))
        val futures = env.tx {
            env.locks.lock(slotKey(stop))
            tasks.mapIndexed { index, task -> submit(task).also { awaitLockWaiters(index + 1) } }
        }

        return futures.map { it.await() }
    }
}

/** 정류장 기본 광고면의 잠금 키 */
fun slotKey(stop: StopInfo): String = BookingLockKey.slot(stop.id, StopSlot.DEFAULT_NO)

/** [PostgresIt.submit]으로 시작한 작업의 결과를 기다린다. 제한 시간 안에 끝나지 않으면 실패한다 */
fun <T> Future<Result<T>>.await(): Result<T> = get(40, TimeUnit.SECONDS)

/** [condition]이 참이 될 때까지 짧은 간격으로 확인한다. 10초 안에 참이 되지 않으면 실패한다 */
fun awaitUntil(description: String, condition: () -> Boolean) {
    Awaitility.await(description).atMost(Duration.ofSeconds(10)).pollInterval(Duration.ofMillis(20)).until { condition() }
}

/** 예외의 원인을 따라가 처음 만난 SQLSTATE */
fun sqlStateOf(error: Throwable?): String? =
    generateSequence(error) { it.cause }.filterIsInstance<SQLException>().firstOrNull()?.sqlState
