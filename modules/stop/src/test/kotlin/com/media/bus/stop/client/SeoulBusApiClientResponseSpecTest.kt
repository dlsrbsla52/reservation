package com.media.bus.stop.client

import com.media.bus.common.exceptions.ServiceException
import com.media.bus.stop.dto.external.SeoulBusStopRow
import com.media.bus.stop.result.StopResult
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.catchThrowable
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertTimeoutPreemptively
import java.net.InetAddress
import java.net.InetSocketAddress
import java.time.Duration
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/** 이 컴퓨터에 띄운 가짜 서버로 공공 API 응답 해석과 제한 시간을 확인한다 */
@DisplayName("SeoulBusApiClient — 응답 해석과 제한 시간")
class SeoulBusApiClientResponseSpecTest {

    private val released = CountDownLatch(1)
    private val executor: ExecutorService = Executors.newVirtualThreadPerTaskExecutor()
    private val server: HttpServer = HttpServer.create(InetSocketAddress(InetAddress.getByName(LOOPBACK), 0), 0)

    @AfterEach
    fun stopServer() {
        released.countDown()
        server.stop(0)
        executor.shutdownNow()
    }

    @Test
    fun `정상 응답이면 전체 정류소 수를 준다`() {
        val client = clientFor { it.respond(200, bodyOf(totalCount = 11_234, rows = listOf(rowJson("900000001", "가나 정류장")))) }

        assertThat(client.fetchTotalCount()).isEqualTo(11_234)
    }

    @Test
    fun `정상 응답이면 정류소 행을 받은 순서대로 준다`() {
        val rows = listOf(
            rowJson("900000003", "다라 정류장"),
            rowJson("900000001", "가나 정류장"),
            rowJson("900000002", "마바 정류장"),
        )
        val client = clientFor { it.respond(200, bodyOf(totalCount = 3, rows = rows)) }

        assertThat(client.fetchStops(1, 3)).containsExactly(
            SeoulBusStopRow("900000003", "다라 정류장", "127.01", "37.51", "90001", "중앙차로"),
            SeoulBusStopRow("900000001", "가나 정류장", "127.01", "37.51", "90001", "중앙차로"),
            SeoulBusStopRow("900000002", "마바 정류장", "127.01", "37.51", "90001", "중앙차로"),
        )
    }

    @Test
    fun `서버가 연결만 받고 응답하지 않으면 제한 시간 뒤 S0011 로 끝난다`() {
        val client = clientFor(SHORT_READ_TIMEOUT) { released.await() }

        assertFailsInTime(StopResult.SEOUL_API_ERROR) { client.fetchTotalCount() }
        assertFailsInTime(StopResult.SEOUL_API_ERROR) { client.fetchStops(1, 3) }
    }

    @Test
    fun `서버가 본문 일부만 보내고 멈추면 제한 시간 뒤 S0011 로 끝난다`() {
        val client = clientFor(SHORT_READ_TIMEOUT) { exchange ->
            val body = bodyOf(totalCount = 1, rows = listOf(rowJson("900000001", "가나 정류장"))).toByteArray()
            exchange.responseHeaders.add("Content-Type", JSON)
            exchange.sendResponseHeaders(200, body.size.toLong())
            exchange.responseBody.write(body, 0, body.size / 2)
            exchange.responseBody.flush()
            released.await()
        }

        assertFailsInTime(StopResult.SEOUL_API_ERROR) { client.fetchTotalCount() }
        assertFailsInTime(StopResult.SEOUL_API_ERROR) { client.fetchStops(1, 3) }
    }

    @Test
    fun `HTTP 500 이면 S0011 로 끝난다`() {
        val client = clientFor { it.respond(500, "{}") }

        assertFailsInTime(StopResult.SEOUL_API_ERROR) { client.fetchTotalCount() }
    }

    @Test
    fun `결과 코드가 INFO-000 이 아니면 S0011 로 끝난다`() {
        val client = clientFor { it.respond(200, bodyOf(totalCount = 0, rows = emptyList(), resultCode = "ERROR-500")) }

        assertFailsInTime(StopResult.SEOUL_API_ERROR) { client.fetchTotalCount() }
        assertFailsInTime(StopResult.SEOUL_API_ERROR) { client.fetchStops(1, 3) }
    }

    @Test
    fun `본문이 빈 객체면 S0010 으로 끝난다`() {
        val client = clientFor { it.respond(200, "{}") }

        assertFailsInTime(StopResult.SEOUL_API_PARSE_FAIL) { client.fetchTotalCount() }
    }

    @Test
    fun `설정을 주지 않아도 연결과 읽기 제한 시간이 있다`() {
        val properties = SeoulApiProperties(key = DUMMY_KEY)

        assertThat(properties.connectTimeout).isPositive()
        assertThat(properties.readTimeout).isPositive()
    }

    @Test
    fun `설정을 문자열로 바꿔도 API 키가 들어가지 않는다`() {
        assertThat(SeoulApiProperties(key = DUMMY_KEY).toString()).doesNotContain(DUMMY_KEY)
    }

    /** 모든 요청에 handler로 답하는 가짜 서버를 띄우고 그 서버에 붙은 클라이언트를 만든다 */
    private fun clientFor(readTimeout: Duration = AMPLE_READ_TIMEOUT, handler: (HttpExchange) -> Unit): SeoulBusApiClient {
        server.executor = executor
        server.createContext("/") { exchange -> handler(exchange) }
        server.start()

        return SeoulBusApiClient(
            SeoulApiProperties(
                key = DUMMY_KEY,
                baseUrl = "http://$LOOPBACK:${server.address.port}",
                connectTimeout = Duration.ofSeconds(2),
                readTimeout = readTimeout,
            ),
        )
    }

    private fun HttpExchange.respond(status: Int, body: String) {
        val bytes = body.toByteArray()
        responseHeaders.add("Content-Type", JSON)
        sendResponseHeaders(status, bytes.size.toLong())
        responseBody.use { it.write(bytes) }
    }

    private fun assertFailsInTime(expected: StopResult, call: () -> Unit) {
        val thrown = assertTimeoutPreemptively(TEST_LIMIT) { catchThrowable { call() } }

        assertThat(thrown).isInstanceOf(ServiceException::class.java)
        assertThat((thrown as ServiceException).result).isEqualTo(expected)
    }

    private fun bodyOf(
        totalCount: Int,
        rows: List<String>,
        resultCode: String = "INFO-000",
    ): String =
        """{"busStopLocationXyInfo":{"list_total_count":$totalCount,"RESULT":{"CODE":"$resultCode","MESSAGE":"테스트 메시지"},""" +
            """"row":[${rows.joinToString(",")}]}}"""

    private fun rowJson(stopsNo: String, name: String): String =
        """{"STOPS_NO":"$stopsNo","STOPS_NM":"$name","XCRD":"127.01","YCRD":"37.51","NODE_ID":"90001","STOPS_TYPE":"중앙차로"}"""

    private companion object {

        const val LOOPBACK = "127.0.0.1"
        const val DUMMY_KEY = "dummy-seoul-api-key"
        const val JSON = "application/json;charset=UTF-8"
        val AMPLE_READ_TIMEOUT: Duration = Duration.ofSeconds(10)
        val SHORT_READ_TIMEOUT: Duration = Duration.ofMillis(500)
        val TEST_LIMIT: Duration = Duration.ofSeconds(10)
    }
}
