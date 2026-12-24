package com.media.bus.campaign.storage

import com.media.bus.campaign.result.CampaignResult
import com.media.bus.common.exceptions.ServiceException
import com.media.bus.common.test.LogCapture
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import org.apache.logging.log4j.Level
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.assertTimeoutPreemptively
import org.springframework.http.HttpStatus
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.URI
import java.net.URLDecoder
import java.time.Duration
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors

/** 버킷 없음 구분, 덮어쓰기 방지 서명, URL 만료 보정, 저장소 시간 제한 */
@DisplayName("비공개 저장소 버킷 없음·덮어쓰기 방지·만료 보정·시간 제한")
class CampaignStorageSpecTest {

    private val s3 = FakeS3()
    private val properties = CampaignStorageProperties(
        endpoint = s3.url,
        region = "us-east-1",
        bucket = "test-campaign",
        accessKey = "test-access-key",
        secretKey = "test-secret-key",
        pathStyle = true,
        allowDefaultCredentials = false,
        apiCallTimeout = Duration.ofSeconds(60),
        apiCallAttemptTimeout = Duration.ofSeconds(30),
    )
    private val storage = CampaignStorage(properties)

    @AfterEach
    fun stopServer() {
        s3.close()
    }

    @Test
    fun `범위 읽기에서 버킷이 없으면 객체 없음이 아니라 저장소 오류다`() {
        s3.respond(404, errorBody("NoSuchBucket"))

        assertStorageError { storage.readRange(KEY, 0, 10) }
    }

    @Test
    fun `범위 읽기에서 객체가 없거나 본문 없는 404면 null이다`() {
        listOf(errorBody("NoSuchKey"), ByteArray(0)).forEach { body ->
            s3.respond(404, body)

            assertThat(storage.readRange(KEY, 0, 10)).isNull()
        }
    }

    @Test
    fun `HEAD는 버킷이 없는 경우를 구분할 수 없어 404면 null이다`() {
        s3.respond(404)

        assertThat(storage.head(KEY)).isNull()
    }

    @Test
    fun `업로드 URL은 같은 키가 이미 있으면 거절되도록 If-None-Match를 서명하고 헤더로 돌려준다`() {
        val upload = storage.presignUpload(KEY, "image/png", 1234)

        assertThat(query(upload.url).getValue("X-Amz-SignedHeaders").split(';'))
            .contains("content-length", "content-type", "host", "if-none-match")
        assertThat(upload.headers).isEqualTo(mapOf("Content-Type" to "image/png", "If-None-Match" to "*"))
    }

    @Test
    fun `업로드 URL 만료가 1초 미만이면 1초로 서명한다`() {
        listOf(Duration.ZERO, Duration.ofSeconds(-1), Duration.ofDays(-1), Duration.ofMillis(500)).forEach { configured ->
            assertExpires(presignUpload(configured), configured, 1)
        }
    }

    @Test
    fun `업로드 URL 만료가 7일을 넘으면 7일로 서명한다`() {
        listOf(Duration.ofDays(7).plusSeconds(1), Duration.ofDays(30)).forEach { configured ->
            assertExpires(presignUpload(configured), configured, 604_800)
        }
    }

    @Test
    fun `업로드 URL 만료가 1초에서 7일 사이면 설정값 그대로 서명한다`() {
        listOf(Duration.ofSeconds(1), Duration.ofMinutes(10), Duration.ofDays(7)).forEach { configured ->
            assertExpires(presignUpload(configured), configured, configured.toSeconds())
        }
    }

    @Test
    fun `내려받기 URL 만료가 0이거나 음수거나 5분을 넘으면 정확히 300초다`() {
        OUT_OF_RANGE_DOWNLOAD_EXPIRIES.forEach { configured ->
            assertExpires(presignDownload(configured), configured, 300)
        }
    }

    @Test
    fun `내려받기 URL 만료가 0보다 크고 1초 미만이면 1초다`() {
        listOf(Duration.ofMillis(1), Duration.ofMillis(500)).forEach { configured ->
            assertExpires(presignDownload(configured), configured, 1)
        }
    }

    @Test
    fun `내려받기 URL 만료가 1초에서 5분 사이면 설정값 그대로다`() {
        listOf(1L, 120L, 299L, 300L).forEach { seconds ->
            val configured = Duration.ofSeconds(seconds)

            assertExpires(presignDownload(configured), configured, seconds)
        }
    }

    @Test
    fun `내려받기 만료 설정이 0 이하거나 5분을 넘으면 저장소를 만들 때 경고를 남긴다`() {
        OUT_OF_RANGE_DOWNLOAD_EXPIRIES.forEach { configured ->
            assertThat(levelsLoggedOnCreate(properties.copy(downloadExpiry = configured)))
                .`as`(configured.toString())
                .isNotEmpty()
                .containsOnly(Level.WARN)
        }
    }

    @Test
    fun `내려받기 만료 설정이 정상이면 저장소를 만들 때 경고를 남기지 않는다`() {
        listOf(Duration.ofMillis(500), Duration.ofSeconds(1), Duration.ofMinutes(2), Duration.ofMinutes(5)).forEach { configured ->
            assertThat(levelsLoggedOnCreate(properties.copy(downloadExpiry = configured)))
                .`as`(configured.toString())
                .isEmpty()
        }
        assertThat(levelsLoggedOnCreate(properties)).isEmpty()
    }

    @Test
    fun `시도 한 번의 제한 시간보다 응답이 느리면 HEAD와 범위 읽기는 저장소 오류다`() {
        assertStalledCallsFail(properties.copy(apiCallAttemptTimeout = SHORT_TIMEOUT))
    }

    @Test
    fun `호출 전체의 제한 시간보다 응답이 느리면 HEAD와 범위 읽기는 저장소 오류다`() {
        assertStalledCallsFail(properties.copy(apiCallTimeout = SHORT_TIMEOUT))
    }

    /** 응답이 오지 않는 저장소에서도 SDK 기본 소켓 제한(30초)보다 먼저 설정한 제한 시간으로 끝나는지 본다 */
    private fun assertStalledCallsFail(limited: CampaignStorageProperties) {
        val limitedStorage = CampaignStorage(limited)
        s3.respond(404)
        assertThat(storage.head(KEY)).isNull()
        s3.stall()

        assertTimeoutPreemptively(TIME_LIMIT) {
            assertStorageError { limitedStorage.head(KEY) }
        }
        assertTimeoutPreemptively(TIME_LIMIT) {
            assertStorageError { limitedStorage.readRange(KEY, 0, 10) }
        }
    }

    private fun assertStorageError(block: () -> Unit) {
        val thrown = assertThrows<ServiceException> { block() }

        assertThat(thrown.result).isEqualTo(CampaignResult.STORAGE_ERROR)
        assertThat(thrown.result.code).isEqualTo("G0011")
        assertThat(thrown.httpStatus).isEqualTo(HttpStatus.INTERNAL_SERVER_ERROR)
        assertThat(thrown.cause).isNotNull()
    }

    /** 서명한 유효 시간과 응답의 만료 시각이 모두 기대한 초와 같은지 본다 */
    private fun assertExpires(
        presigned: PresignedUrl,
        configured: Duration,
        expectedSeconds: Long,
    ) {
        val query = query(presigned.url)
        val signedAt = LocalDateTime.parse(query.getValue("X-Amz-Date"), SIGNED_AT_FORMAT).toInstant(ZoneOffset.UTC)
        val expiresAt: Instant = presigned.expiresAt.toInstant().truncatedTo(ChronoUnit.SECONDS)

        assertThat(query.getValue("X-Amz-Expires")).`as`(configured.toString()).isEqualTo(expectedSeconds.toString())
        assertThat(expiresAt).`as`(configured.toString()).isEqualTo(signedAt.plusSeconds(expectedSeconds))
    }

    private fun presignUpload(expiry: Duration): PresignedUrl =
        CampaignStorage(properties.copy(uploadExpiry = expiry)).presignUpload(KEY, "image/png", 1234)

    private fun presignDownload(expiry: Duration): PresignedUrl =
        CampaignStorage(properties.copy(downloadExpiry = expiry)).presignDownload("reports/a.html", null)

    private fun levelsLoggedOnCreate(created: CampaignStorageProperties): List<Level> =
        LogCapture.of(CampaignStorage::class, Level.WARN) { CampaignStorage(created) }.map { it.level }

    private fun query(url: String): Map<String, String> = URI.create(url).rawQuery.split('&').associate {
        it.substringBefore('=') to URLDecoder.decode(it.substringAfter('='), Charsets.UTF_8)
    }

    private fun errorBody(code: String): ByteArray = "<Error><Code>$code</Code><Message>test</Message></Error>".toByteArray()

    /** 가짜 S3가 돌려줄 응답 */
    private class PlannedResponse(
        val status: Int,
        val body: ByteArray,
    )

    /** 정해 둔 응답을 돌려주거나 닫힐 때까지 응답하지 않는 가짜 S3 */
    private class FakeS3 : AutoCloseable {

        private val released = CountDownLatch(1)

        @Volatile
        private var stalled = false

        @Volatile
        private var planned = PlannedResponse(200, ByteArray(0))
        private val server = HttpServer.create(InetSocketAddress(InetAddress.getByName(LOCALHOST), 0), 0).apply {
            executor = Executors.newVirtualThreadPerTaskExecutor()
            createContext("/") { answer(it) }
            start()
        }
        val url = "http://$LOCALHOST:${server.address.port}"

        fun respond(status: Int, body: ByteArray = ByteArray(0)) {
            planned = PlannedResponse(status, body)
        }

        fun stall() {
            stalled = true
        }

        private fun answer(exchange: HttpExchange) {
            exchange.use { if (stalled) released.await() else reply(it) }
        }

        private fun reply(exchange: HttpExchange) {
            val response = planned
            exchange.requestBody.readAllBytes()
            exchange.sendResponseHeaders(response.status, if (response.body.isEmpty()) -1 else response.body.size.toLong())
            if (response.body.isNotEmpty()) exchange.responseBody.write(response.body)
        }

        override fun close() {
            released.countDown()
            server.stop(0)
        }
    }

    companion object {

        private const val LOCALHOST = "127.0.0.1"
        private const val KEY = "creative/a.png"
        private val SHORT_TIMEOUT = Duration.ofMillis(300)
        private val TIME_LIMIT = Duration.ofSeconds(20)
        private val SIGNED_AT_FORMAT = DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'")
        private val OUT_OF_RANGE_DOWNLOAD_EXPIRIES = listOf(
            Duration.ZERO,
            Duration.ofSeconds(-1),
            Duration.ofDays(-1),
            Duration.ofMinutes(5).plusSeconds(1),
            Duration.ofHours(1),
            Duration.ofDays(8),
        )
    }
}
