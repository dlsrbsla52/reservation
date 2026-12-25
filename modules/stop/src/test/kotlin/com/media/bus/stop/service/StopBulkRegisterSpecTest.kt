package com.media.bus.stop.service

import com.media.bus.common.exceptions.BusinessException
import com.media.bus.common.exceptions.ServiceException
import com.media.bus.common.test.CapturedLog
import com.media.bus.common.test.LogCapture
import com.media.bus.stop.client.SeoulBusApiClient
import com.media.bus.stop.dto.external.SeoulBusStopRow
import com.media.bus.stop.dto.response.StopBulkRegisterResult
import com.media.bus.stop.entity.StopTable
import com.media.bus.stop.entity.StopUpdateHistoryTable
import com.media.bus.stop.repository.StopRepository
import com.media.bus.stop.result.StopResult
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.apache.logging.log4j.Level
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.catchThrowable
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.SchemaUtils
import org.jetbrains.exposed.v1.jdbc.deleteAll
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.springframework.data.redis.RedisConnectionFailureException
import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.data.redis.core.ValueOperations
import org.springframework.data.redis.core.script.RedisScript
import org.springframework.http.HttpStatus
import java.time.Duration
import java.util.UUID

/** 공공 API 전체 적재가 모자란 응답과 Redis 장애에서 어떻게 끝나는지 확인한다. 페이지 저장은 H2에 실제로 한다 */
@DisplayName("공공 API 정류소 일괄 등록")
class StopBulkRegisterSpecTest {

    private val valueOps = mockk<ValueOperations<String, String>>().also {
        every { it.setIfAbsent(any(), any(), any<Duration>()) } returns true
    }
    private val redisTemplate = mockk<StringRedisTemplate>().also {
        every { it.opsForValue() } returns valueOps
        every { it.execute(any<RedisScript<Long>>(), any<List<String>>(), *anyVararg()) } returns 1L
    }
    private val seoulBusApiClient = mockk<SeoulBusApiClient>()
    private val realPersistService = StopBulkPersistService(StopRepository())
    private val persistService = mockk<StopBulkPersistService>().also {
        every { it.persistPage(any()) } answers {
            val rows = firstArg<List<SeoulBusStopRow>>()

            transaction(database) { realPersistService.persistPage(rows) }
        }
    }
    private val service = StopRegisterService(seoulBusApiClient, persistService, redisTemplate)

    @BeforeEach
    fun clear() {
        transaction(database) {
            StopUpdateHistoryTable.deleteAll()
            StopTable.deleteAll()
        }
    }

    @Test
    fun `전체 수가 0이면 S0031 로 끝난다`() {
        stubApi(totalCount = 0, pageSize = 2)

        assertIncomplete()
        assertThat(savedStopNos()).isEmpty()
    }

    @Test
    fun `중간 페이지가 모자라면 S0031 로 끝나고 앞 페이지만 남는다`() {
        stubApi(totalCount = 6, pageSize = 2, listOf(row(1), row(2)), listOf(row(3)), listOf(row(5), row(6)))

        assertIncomplete()
        assertThat(savedStopNos()).containsExactly(stopNo(1), stopNo(2))
    }

    @Test
    fun `중간 페이지가 비면 S0031 로 끝나고 앞 페이지만 남는다`() {
        stubApi(totalCount = 6, pageSize = 2, listOf(row(1), row(2)), emptyList(), listOf(row(5), row(6)))

        assertIncomplete()
        assertThat(savedStopNos()).containsExactly(stopNo(1), stopNo(2))
    }

    @Test
    fun `마지막 페이지가 비면 S0031 로 끝나고 앞 페이지는 남는다`() {
        stubApi(totalCount = 4, pageSize = 2, listOf(row(1), row(2)), emptyList())

        assertIncomplete()
        assertThat(savedStopNos()).containsExactly(stopNo(1), stopNo(2))
    }

    @Test
    fun `마지막 페이지가 일부만 모자라면 성공한다`() {
        stubApi(totalCount = 4, pageSize = 2, listOf(row(1), row(2)), listOf(row(3)))

        val result = service.registerAllFromPublicApi()

        assertThat(result.savedCount).isEqualTo(3)
        assertThat(savedStopNos()).containsExactly(stopNo(1), stopNo(2), stopNo(3))
    }

    @Test
    fun `적재가 실패해도 락을 해제하려고 한다`() {
        stubApi(totalCount = 4, pageSize = 2, listOf(row(1), row(2)), emptyList())

        assertIncomplete()
        verify { redisTemplate.execute(any<RedisScript<Long>>(), any<List<String>>(), *anyVararg()) }
    }

    @Test
    fun `모든 페이지를 저장한 뒤 락 해제가 실패해도 결과를 정상으로 돌려준다`() {
        stubApi(totalCount = 3, pageSize = 2, listOf(row(1), row(2)), listOf(row(3)))
        failLockRelease()

        val result = service.registerAllFromPublicApi()

        assertThat(result).isEqualTo(StopBulkRegisterResult(3, 0, 0, 0, 3))
        assertThat(savedStopNos()).containsExactly(stopNo(1), stopNo(2), stopNo(3))
    }

    @Test
    fun `적재와 락 해제가 모두 실패하면 적재의 원래 예외가 나간다`() {
        val apiFailure = ServiceException(StopResult.SEOUL_API_ERROR)
        stubApi(totalCount = 3, pageSize = 2)
        every { seoulBusApiClient.fetchStops(any(), any()) } throws apiFailure
        failLockRelease()

        assertThat(catchThrowable { service.registerAllFromPublicApi() }).isSameAs(apiFailure)
    }

    @Test
    fun `락을 얻을 때 Redis 가 실패하면 그 예외가 나가고 공공 API 를 부르지 않는다`() {
        val redisFailure = RedisConnectionFailureException("Redis 연결 실패")
        stubApi(totalCount = 1, pageSize = 2, listOf(row(1)))
        every { valueOps.setIfAbsent(any(), any(), any<Duration>()) } throws redisFailure

        assertThat(catchThrowable { service.registerAllFromPublicApi() }).isSameAs(redisFailure)
        verify(exactly = 0) { seoulBusApiClient.fetchTotalCount() }
        verify(exactly = 0) { seoulBusApiClient.fetchStops(any(), any()) }
    }

    @Test
    fun `여러 페이지의 건수를 더해 돌려준다`() {
        transaction(database) { realPersistService.persistPage(listOf(row(1), row(2), row(3))) }
        stubApi(
            totalCount = 10,
            pageSize = 4,
            listOf(row(1), row(2, name = "바뀐 정류장"), row(4), row(5, xCrd = "좌표없음")),
            listOf(row(3, name = "바뀐 정류장"), row(6), row(7), row(8, xCrd = "좌표없음")),
            listOf(row(9), row(10, xCrd = "좌표없음")),
        )

        val result = service.registerAllFromPublicApi()

        assertThat(result).isEqualTo(
            StopBulkRegisterResult(savedCount = 4, updatedCount = 2, skippedCount = 1, failedCount = 3, totalCount = 10),
        )
    }

    @Test
    fun `모르는 유형은 유형 값마다 한 번만 정류소 ID와 함께 경고로 남긴다`() {
        stubApi(
            totalCount = 6,
            pageSize = 3,
            listOf(row(1, type = "지어낸유형"), row(2, type = "지어낸유형"), row(3)),
            listOf(row(4, type = "지어낸유형"), row(5, type = "꾸며낸값"), row(6)),
        )

        val warnings = LogCapture.of(StopRegisterService::class, Level.WARN) { service.registerAllFromPublicApi() }
            .filter { it.level == Level.WARN }

        assertWarnedOnce(warnings, "지어낸유형", listOf(stopNo(1), stopNo(2), stopNo(4)))
        assertWarnedOnce(warnings, "꾸며낸값", listOf(stopNo(5)))
    }

    /** 공공 API가 전체 수와 페이지들을 주게 한다. 페이지는 요청 범위 순서대로 준다 */
    private fun stubApi(
        totalCount: Int,
        pageSize: Int,
        vararg pages: List<SeoulBusStopRow>,
    ) {
        every { seoulBusApiClient.pageSize } returns pageSize
        every { seoulBusApiClient.fetchTotalCount() } returns totalCount
        pages.forEachIndexed { index, rows ->
            val start = index * pageSize + 1

            every { seoulBusApiClient.fetchStops(start, minOf(start + pageSize - 1, totalCount)) } returns rows
        }
    }

    private fun failLockRelease() {
        every { redisTemplate.execute(any<RedisScript<Long>>(), any<List<String>>(), *anyVararg()) } throws
            RedisConnectionFailureException("Redis 연결 실패")
    }

    private fun assertIncomplete() {
        val thrown = catchThrowable { service.registerAllFromPublicApi() }

        assertThat(thrown).isInstanceOf(BusinessException::class.java)
        assertThat((thrown as BusinessException).result).isEqualTo(StopResult.SEOUL_API_INCOMPLETE)
        assertThat(thrown.httpStatus).isEqualTo(HttpStatus.CONFLICT)
    }

    /** 유형 값이 든 경고가 한 줄이고, 그 유형으로 온 정류소 ID가 들어 있는지 확인한다 */
    private fun assertWarnedOnce(
        warnings: List<CapturedLog>,
        type: String,
        stopNos: List<String>,
    ) {
        val messages = warnings.map { it.message }.filter { type in it }

        assertThat(messages).hasSize(1)
        assertThat(messages.single()).containsAnyOf(*stopNos.toTypedArray())
    }

    private fun savedStopNos(): List<String> = transaction(database) {
        StopTable.selectAll().map { it[StopTable.stopId] }.sorted()
    }

    private fun row(
        number: Int,
        name: String = "테스트 정류장",
        xCrd: String = "127.01",
        type: String = "중앙차로",
    ) = SeoulBusStopRow(stopNo(number), name, xCrd, "37.51", "90001", type)

    private fun stopNo(number: Int): String = "%09d".format(900_000_000 + number)

    private companion object {

        val database: Database by lazy {
            Database.connect(
                "jdbc:h2:mem:bulk_register_${UUID.randomUUID().toString().take(8)};MODE=PostgreSQL;DB_CLOSE_DELAY=-1",
                driver = "org.h2.Driver",
            ).also {
                transaction(it) {
                    exec("CREATE SCHEMA IF NOT EXISTS stop")
                    SchemaUtils.create(StopTable, StopUpdateHistoryTable)
                }
            }
        }
    }
}
