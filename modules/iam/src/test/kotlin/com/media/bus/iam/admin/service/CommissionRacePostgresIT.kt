package com.media.bus.iam.admin.service

import com.media.bus.common.exceptions.BusinessException
import com.media.bus.common.test.PostgresTestDatabase
import com.media.bus.iam.admin.repository.CommissionRateHistoryRepository
import com.media.bus.iam.admin.repository.ContractCommissionOverrideRepository
import com.media.bus.iam.admin.repository.ManagerCommissionRepository
import org.assertj.core.api.Assertions.assertThat
import org.jetbrains.exposed.v1.core.DatabaseConfig
import org.jetbrains.exposed.v1.spring7.transaction.ExposedSpringTransactionAttributeSource
import org.jetbrains.exposed.v1.spring7.transaction.SpringTransactionManager
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable
import org.springframework.context.annotation.AnnotationConfigApplicationContext
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.context.annotation.Primary
import org.springframework.jdbc.datasource.DriverManagerDataSource
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.annotation.EnableTransactionManagement
import java.math.BigDecimal
import java.sql.Connection
import java.sql.DriverManager
import java.sql.SQLException
import java.time.Duration
import java.util.*
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.function.Supplier
import javax.sql.DataSource

/** 정산 비율을 동시에 바꾸거나 처음 등록해도 이력이 이어지고 중복 등록은 409인지 실제 PostgreSQL로 확인한다(기본 비활성) */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@EnabledIfEnvironmentVariable(named = "IAM_IT_JDBC_URL", matches = ".+")
@DisplayName("정산 비율 동시 변경 PostgreSQL 검증")
class CommissionRacePostgresIT {

    private lateinit var database: PostgresTestDatabase
    private lateinit var race: LockRace
    private lateinit var context: AnnotationConfigApplicationContext
    private lateinit var service: AdminCommissionService

    @BeforeAll
    fun setUp() {
        database = PostgresTestDatabase.create("IAM", "iam_it_commission_race", "db/changelog/iam/db.changelog-master.xml")
        race = LockRace(database)
        context = lockRaceContext(database, AdminCommissionService::class.java) {
            AdminCommissionService(ManagerCommissionRepository(), ContractCommissionOverrideRepository(), CommissionRateHistoryRepository())
        }
        service = context.getBean(AdminCommissionService::class.java)
    }

    @AfterAll
    fun tearDown() {
        if (::context.isInitialized) context.close()
        if (::database.isInitialized) database.close()
    }

    @Test
    fun `기본 비율을 동시에 12와 15로 바꾸면 매번 두 이력이 이어지고 마지막 이력이 최종 비율이다`() {
        repeat(ROUNDS) {
            val memberId = UUID.randomUUID()
            val adminId = UUID.randomUUID()
            service.initManagerCommission(memberId)

            val outcomes = race.overlap(
                requests = RATES.size,
                hold = { it.runSql("SELECT id FROM auth.manager_commission WHERE member_id = ? FOR UPDATE", memberId) },
                finish = Connection::commit,
            ) { index -> service.updateManagerCommissionRate(memberId, BigDecimal(RATES[index]), adminId) }

            assertThat(outcomes).containsOnlyNulls()
            val last = race.query("SELECT commission_rate FROM auth.manager_commission WHERE member_id = ?", memberId).single()
            assertThat(last).isIn(RATES)
            assertThat(race.query("$HISTORY WHERE member_id = ? AND changed_by = ?", memberId, adminId))
                .containsExactlyInAnyOrderElementsOf(chainEndingWith(last))
        }
    }

    @Test
    fun `이미 있는 계약별 비율을 동시에 12와 15로 바꾸면 매번 두 이력이 이어지고 마지막 이력이 최종 비율이다`() {
        repeat(ROUNDS) {
            val contractId = UUID.randomUUID()
            val memberId = UUID.randomUUID()
            val adminId = UUID.randomUUID()
            service.upsertContractCommissionOverride(contractId, memberId, BigDecimal("10.00"), UUID.randomUUID())

            val outcomes = race.overlap(
                requests = RATES.size,
                hold = { it.runSql("SELECT id FROM auth.contract_commission_override WHERE contract_id = ? FOR UPDATE", contractId) },
                finish = Connection::commit,
            ) { index -> service.upsertContractCommissionOverride(contractId, memberId, BigDecimal(RATES[index]), adminId) }

            assertThat(outcomes).containsOnlyNulls()
            val last = overrideRates(contractId).single()
            assertThat(last).isIn(RATES)
            assertThat(race.query("$HISTORY WHERE contract_id = ? AND changed_by = ?", contractId, adminId))
                .containsExactlyInAnyOrderElementsOf(chainEndingWith(last))
        }
    }

    @Test
    fun `계약별 비율의 첫 등록이 겹치면 매번 하나만 저장되고 나머지는 모두 A0070(409)이며 이력도 저장된 것만 남는다`() {
        repeat(ROUNDS) {
            val contractId = UUID.randomUUID()
            val memberId = UUID.randomUUID()

            val outcomes = race.overlap(
                requests = CONCURRENCY,
                hold = { it.insertOverride(contractId) },
                finish = Connection::rollback,
            ) { index -> service.upsertContractCommissionOverride(contractId, memberId, rateOf(index), UUID.randomUUID()) }

            assertThat(outcomes.filterNotNull()).hasSize(CONCURRENCY - 1).containsOnly("A0070/409")
            val saved = rateOf(outcomes.indexOf(null)).toPlainString()
            assertThat(overrideRates(contractId)).containsExactly(saved)
            assertThat(race.query("$HISTORY WHERE contract_id = ?", contractId)).containsExactly("없음→$saved")
        }
    }

    @Test
    fun `같은 계약의 비율이 커밋되기 전에 등록하면 그 커밋을 기다린 뒤 A0070(409)이고 먼저 넣은 행만 남고 이력은 남지 않는다`() {
        val contractId = UUID.randomUUID()

        val outcomes = race.overlap(
            requests = 1,
            hold = { it.insertOverride(contractId) },
            finish = Connection::commit,
        ) { service.upsertContractCommissionOverride(contractId, UUID.randomUUID(), BigDecimal("12.00"), UUID.randomUUID()) }

        assertThat(outcomes).containsExactly("A0070/409")
        assertThat(overrideRates(contractId)).containsExactly(HOLDER_RATE)
        assertThat(race.query("$HISTORY WHERE contract_id = ?", contractId)).isEmpty()
    }

    /** 10.00에서 시작해 RATES를 한 번씩 거쳐 last로 끝나는 이력 두 줄 */
    private fun chainEndingWith(last: String): List<String> = RATES.first { it != last }.let { listOf("10.00→$it", "$it→$last") }

    private fun rateOf(index: Int): BigDecimal = BigDecimal("${20 + index}.00")

    private fun overrideRates(contractId: UUID): List<String> =
        race.query("SELECT commission_rate FROM auth.contract_commission_override WHERE contract_id = ?", contractId)

    private fun Connection.insertOverride(contractId: UUID) = runSql(
        "INSERT INTO auth.contract_commission_override (id, contract_id, member_id, commission_rate, updated_by) " +
            "VALUES (gen_random_uuid(), ?, gen_random_uuid(), $HOLDER_RATE, gen_random_uuid())",
        contractId,
    )

    private companion object {

        const val ROUNDS = 10
        const val CONCURRENCY = 6
        const val HOLDER_RATE = "11.00"
        const val HISTORY = "SELECT coalesce(previous_rate::text, '없음') || '→' || new_rate::text FROM auth.commission_rate_history"
        val RATES = listOf("12.00", "15.00")
    }
}

/** 요청마다 따로 커밋하고 재시도하지 않는 Spring 트랜잭션 설정 */
@Configuration(proxyBeanMethods = false)
@EnableTransactionManagement
class LockRaceTransactionConfig {

    @Bean
    fun transactionManager(dataSource: DataSource): PlatformTransactionManager =
        SpringTransactionManager(dataSource, DatabaseConfig { defaultMaxAttempts = 1 })

    @Bean
    @Primary
    fun exposedTransactionAttributeSource() = ExposedSpringTransactionAttributeSource()
}

/** 서비스 하나를 운영처럼 Spring 트랜잭션 프록시로 띄운다 */
fun <T : Any> lockRaceContext(
    database: PostgresTestDatabase,
    type: Class<T>,
    service: () -> T,
): AnnotationConfigApplicationContext = AnnotationConfigApplicationContext().apply {
    registerBean(DataSource::class.java, Supplier<DataSource> { DriverManagerDataSource(database.url, database.user, database.password) })
    registerBean(type, Supplier<T> { service() })
    register(LockRaceTransactionConfig::class.java)
    refresh()
}

/** 이 연결의 트랜잭션에서 SQL 하나를 실행한다 */
fun Connection.runSql(sql: String, vararg params: Any) {
    prepareStatement(sql).use { statement ->
        params.forEachIndexed { index, param -> statement.setObject(index + 1, param) }
        statement.execute()
    }
}

/** 행을 잡은 트랜잭션 뒤에 요청을 모두 줄 세운 다음 풀어서 요청끼리 반드시 겹치게 한다 */
class LockRace(
    private val database: PostgresTestDatabase,
) {

    /** [hold]로 행을 잡은 채 요청을 보내고, 모두 잠금을 기다리는 것을 본 뒤 [finish]로 푼다. 요청 순서대로 결과를 돌려준다 */
    fun overlap(
        requests: Int,
        hold: (Connection) -> Unit,
        finish: (Connection) -> Unit,
        request: (Int) -> Any,
    ): List<String?> = Executors.newFixedThreadPool(requests).use { pool ->
        val futures = connect().use { holder ->
            holder.autoCommit = false
            hold(holder)
            val submitted = List(requests) { index -> pool.submit(Callable { outcomeOf { request(index) } }) }
            assertThat(awaitLockWaiters(requests)).describedAs("요청 ${requests}개가 모두 잠금을 기다렸는지").isTrue()
            finish(holder)
            submitted
        }

        futures.map { it.get(60, TimeUnit.SECONDS) }
    }

    /** 첫 칸을 문자열로 읽는다 */
    fun query(sql: String, vararg params: Any): List<String> = connect().use { connection ->
        connection.prepareStatement(sql).use { statement ->
            params.forEachIndexed { index, param -> statement.setObject(index + 1, param) }
            statement.executeQuery().use { rows -> generateSequence { if (rows.next()) rows.getString(1) else null }.toList() }
        }
    }

    fun execute(sql: String, vararg params: Any) = connect().use { it.runSql(sql, *params) }

    private fun awaitLockWaiters(expected: Int): Boolean {
        val deadline = System.nanoTime() + Duration.ofSeconds(15).toNanos()

        while (System.nanoTime() < deadline) {
            if (query(LOCK_WAITERS).size == expected) return true
            Thread.sleep(20)
        }

        return false
    }

    /** 성공하면 null, 업무 예외면 "코드/HTTP 상태", 그 밖의 예외면 예외 이름과 SQLSTATE */
    private fun outcomeOf(request: () -> Any): String? = runCatching(request).exceptionOrNull()?.let { failure ->
        val sqlState = generateSequence(failure) { it.cause }.filterIsInstance<SQLException>().firstOrNull()?.sqlState
        (failure as? BusinessException)?.let { "${it.result.code}/${it.httpStatus.value()}" } ?: "${failure.javaClass.simpleName}($sqlState)"
    }

    private fun connect(): Connection = DriverManager.getConnection(database.url, database.user, database.password)

    private companion object {

        const val LOCK_WAITERS = "SELECT pid::text FROM pg_stat_activity WHERE wait_event_type = 'Lock' AND datname = current_database()"
    }
}
