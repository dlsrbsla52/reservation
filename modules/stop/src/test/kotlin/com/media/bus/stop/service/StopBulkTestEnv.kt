package com.media.bus.stop.service

import com.media.bus.stop.client.SeoulBusApiClient
import com.media.bus.stop.dto.external.PublicApiStop
import com.media.bus.stop.dto.external.SeoulBusStopRow
import com.media.bus.stop.entity.StopEntity
import com.media.bus.stop.entity.StopTable
import com.media.bus.stop.entity.StopUpdateHistoryTable
import com.media.bus.stop.entity.enums.StopType
import com.media.bus.stop.repository.StopRepository
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.assertj.core.api.Assertions.catchThrowableOfType
import org.jetbrains.exposed.v1.core.DatabaseConfig
import org.jetbrains.exposed.v1.dao.flushCache
import org.jetbrains.exposed.v1.exceptions.ExposedSQLException
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.JdbcTransaction
import org.jetbrains.exposed.v1.jdbc.SchemaUtils
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.jetbrains.exposed.v1.spring7.transaction.ExposedSpringTransactionAttributeSource
import org.jetbrains.exposed.v1.spring7.transaction.SpringTransactionManager
import org.springframework.context.annotation.AnnotationConfigApplicationContext
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.context.annotation.Import
import org.springframework.context.annotation.Primary
import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.data.redis.core.ValueOperations
import org.springframework.data.redis.core.script.RedisScript
import org.springframework.jdbc.datasource.DriverManagerDataSource
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.annotation.EnableTransactionManagement
import java.math.BigDecimal
import java.time.Duration
import java.util.UUID
import javax.sql.DataSource

/** 일괄 등록 서비스와 페이지 저장 서비스를 운영처럼 Spring 트랜잭션 프록시(재시도 없음)로 잇는 설정 */
@Configuration(proxyBeanMethods = false)
@EnableTransactionManagement
@Import(StopRepository::class, StopBulkPersistService::class, StopRegisterService::class)
class StopBulkTestConfig {

    @Bean
    fun transactionManager(dataSource: DataSource): PlatformTransactionManager =
        SpringTransactionManager(dataSource, DatabaseConfig { defaultMaxAttempts = 1 })

    @Bean
    @Primary
    fun exposedTransactionAttributeSource() = ExposedSpringTransactionAttributeSource()
}

/** 일괄 등록 테스트가 쓰는 DB와 Spring 컨텍스트. 공공 API와 Redis만 목이고, 락은 늘 얻는다 */
class StopBulkTestEnv(
    dataSource: DataSource,
) : AutoCloseable {

    private val database = Database.connect(dataSource, databaseConfig = DatabaseConfig { defaultMaxAttempts = 1 })
    private val valueOps = mockk<ValueOperations<String, String>>().also {
        every { it.setIfAbsent(any(), any(), any<Duration>()) } returns true
    }

    val client = mockk<SeoulBusApiClient>()
    val redisTemplate = mockk<StringRedisTemplate>().also {
        every { it.opsForValue() } returns valueOps
        every { it.execute(any<RedisScript<Long>>(), any<List<String>>(), *anyVararg()) } returns 1L
    }

    private val context = AnnotationConfigApplicationContext().apply {
        beanFactory.registerSingleton("dataSource", dataSource)
        beanFactory.registerSingleton("seoulBusApiClient", client)
        beanFactory.registerSingleton("stringRedisTemplate", redisTemplate)
        register(StopBulkTestConfig::class.java)
        refresh()
    }

    val service: StopRegisterService = context.getBean(StopRegisterService::class.java)

    override fun close() = context.close()

    /** 전체 건수는 부를 때마다 차례로 주고, 페이지는 첫 전체 건수로 나눈 요청 범위 순서대로 준다 */
    fun stubApi(
        pageSize: Int,
        totalCounts: List<Int>,
        vararg pages: List<SeoulBusStopRow>,
    ) {
        every { client.pageSize } returns pageSize
        every { client.fetchTotalCount() } returnsMany totalCounts
        pages.forEachIndexed { index, rows ->
            val start = index * pageSize + 1

            every { client.fetchStops(start, minOf(start + pageSize - 1, totalCounts.first())) } returns rows
        }
    }

    fun <T> tx(block: JdbcTransaction.() -> T): T = transaction(database) { block() }

    /** 정류소들을 트랜잭션 하나로 저장하다 난 DB 오류. 저장은 남지 않는다 */
    fun failureOfSaving(vararg stops: PublicApiStop): ExposedSQLException =
        catchThrowableOfType(ExposedSQLException::class.java) {
            tx {
                stops.forEach { StopEntity.createFromPublicApi(it) }
                flushCache()
            }
        }

    fun savedStopNos(): List<String> = tx { StopTable.selectAll().map { it[StopTable.stopId] }.sorted() }

    fun verifyLockReleased() = verify(exactly = 1) {
        redisTemplate.execute(any<RedisScript<Long>>(), listOf("stop:bulk-register:lock"), any())
    }

    companion object {

        const val UNSAVABLE_NAME = "저장할 수 없는 정류장"

        /** 새 H2 DB로 띄운다. [UNSAVABLE_NAME]인 정류소는 DB의 CHECK 제약이 거절한다 */
        fun h2(): StopBulkTestEnv {
            val name = "bulk_env_${UUID.randomUUID().toString().take(8)}"
            val env = StopBulkTestEnv(DriverManagerDataSource("jdbc:h2:mem:$name;MODE=PostgreSQL;DB_CLOSE_DELAY=-1"))
            env.tx {
                exec("CREATE SCHEMA IF NOT EXISTS stop")
                SchemaUtils.create(StopTable, StopUpdateHistoryTable)
                exec("ALTER TABLE stop.stop ADD CONSTRAINT ck_test_stop_name CHECK (stop_name <> '$UNSAVABLE_NAME')")
            }

            return env
        }
    }
}

/** 번호로 지어낸 9자리 정류소 ID */
fun bulkStopNo(number: Int): String = "%09d".format(900_000_000 + number)

/** 형식 검사를 통과하는 공공 API 행 */
fun bulkRow(
    number: Int,
    name: String = "테스트 정류장",
    nodeId: String = "90001",
) = SeoulBusStopRow(bulkStopNo(number), name, "127.01", "37.51", nodeId, "중앙차로")

/** 이름을 따로 주지 않으면 [bulkRow]와 값이 같은 저장용 정류소 */
fun bulkStop(number: Int, name: String = "테스트 정류장") =
    PublicApiStop(bulkStopNo(number), name, BigDecimal("127.01"), BigDecimal("37.51"), "90001", StopType.CENTER_LANE)
