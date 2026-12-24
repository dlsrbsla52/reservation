package com.media.bus.common.storage

import com.media.bus.common.result.type.CommonResult
import com.media.bus.common.test.LogCapture
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import org.apache.logging.log4j.Level
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatCode
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials
import software.amazon.awssdk.auth.credentials.AwsSessionCredentials
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider
import java.net.InetAddress
import java.net.InetSocketAddress
import java.time.Duration
import java.time.Instant
import java.util.concurrent.CopyOnWriteArrayList

/** 서명 기간 상·하한, 많은 키의 나눠 지우기, 설정 없는 저장소의 삭제 로그 */
@DisplayName("ObjectStorage — 서명 기간 범위·나눠 지우기·설정 없는 삭제")
class ObjectStorageSpecTest {

    private val s3 = FakeS3()
    private val properties = TestProperties(endpoint = s3.url)

    @AfterEach
    fun stopServer() {
        s3.close()
    }

    @Test
    fun `정적 키의 서명 기간은 1초보다 짧으면 1초, 7일보다 길면 7일이다`() {
        TOO_SHORT.forEach { assertThat(staticKeyDuration(it)).`as`(it.toString()).isEqualTo(Duration.ofSeconds(1)) }
        TOO_LONG.forEach { assertThat(staticKeyDuration(it)).`as`(it.toString()).isEqualTo(Duration.ofDays(7)) }
        IN_RANGE.forEach { assertThat(staticKeyDuration(it)).`as`(it.toString()).isEqualTo(it) }
    }

    @Test
    fun `만료가 넉넉한 임시 자격 증명의 서명 기간도 1초와 7일 사이다`() {
        val expiresIn = Duration.ofDays(30)

        TOO_SHORT.forEach { assertThat(sessionDuration(expiresIn, it)).`as`(it.toString()).isEqualTo(Duration.ofSeconds(1)) }
        TOO_LONG.forEach { assertThat(sessionDuration(expiresIn, it)).`as`(it.toString()).isEqualTo(Duration.ofDays(7)) }
        IN_RANGE.forEach { assertThat(sessionDuration(expiresIn, it)).`as`(it.toString()).isEqualTo(it) }
    }

    @Test
    fun `곧 만료되거나 이미 만료된 임시 자격 증명도 만료 앞까지, 짧아도 1초로 서명한다`() {
        val beforeExpiry = Duration.ofMinutes(3).minus(ObjectStorageClientFactory.SIGNATURE_EXPIRY_MARGIN)

        TOO_LONG.forEach { assertThat(sessionDuration(Duration.ofMinutes(3), it)).`as`(it.toString()).isEqualTo(beforeExpiry) }
        (TOO_SHORT + TOO_LONG + IN_RANGE).forEach {
            assertThat(sessionDuration(Duration.ofMinutes(-1), it)).`as`(it.toString()).isEqualTo(Duration.ofSeconds(1))
        }
    }

    @Test
    fun `지울 키가 1000개 이하면 한 번에, 넘으면 1000개 이하로 나눠 모두 보낸다`() {
        listOf(1000 to 1, 1001 to 2, 2001 to 3).forEach { (count, expectedRequests) ->
            val keys = keys(count)
            s3.batches.clear()

            storage(properties).deleteAfterCommit(keys)

            assertThat(s3.batches).`as`("키 $count 개").hasSize(expectedRequests)
            assertAllKeysSent(s3.batches, keys)
        }
    }

    @Test
    fun `앞 묶음이 오류나 거절이어도 뒤 묶음을 보내고 예외를 내지 않는다`() {
        val keys = keys(2001)

        listOf(PlannedResponse(500, ""), PlannedResponse(403, ""), PlannedResponse(200, DELETE_DENIED)).forEach { failure ->
            s3.batches.clear()
            s3.respond { batch -> if (keys.first() in batch) failure else DELETE_OK }

            assertThatCode { storage(properties).deleteAfterCommit(keys) }.doesNotThrowAnyException()

            assertThat(s3.batches.distinct()).`as`(failure.toString()).hasSize(3)
            assertAllKeysSent(s3.batches.distinct(), keys)
        }
    }

    @Test
    fun `모든 묶음이 실패해도 끝까지 보내고 예외를 내지 않는다`() {
        val keys = keys(2001)
        s3.respond { PlannedResponse(500, "") }

        assertThatCode { storage(properties).deleteAfterCommit(keys) }.doesNotThrowAnyException()

        assertThat(s3.batches.distinct()).hasSize(3)
        assertAllKeysSent(s3.batches.distinct(), keys)
    }

    @Test
    fun `저장소 설정이 없으면 삭제는 요청도 예외도 없이 경고 로그를 남긴다`() {
        listOf(
            properties.copy(endpoint = ""),
            properties.copy(bucket = ""),
            properties.copy(secretKey = ""),
            properties.copy(accessKey = "", secretKey = ""),
        ).forEach { notConfigured ->
            val logs = LogCapture.of(ObjectStorage::class, Level.WARN) {
                assertThatCode { storage(notConfigured).deleteAfterCommit(listOf("a.png")) }.doesNotThrowAnyException()
            }

            assertThat(logs.map { it.level }).`as`(notConfigured.toString()).isNotEmpty().containsOnly(Level.WARN)
        }

        assertThat(s3.batches).isEmpty()
    }

    private fun assertAllKeysSent(batches: List<List<String>>, keys: List<String>) {
        assertThat(batches.map { it.size }).allMatch { it in 1..MAX_KEYS_PER_REQUEST }
        assertThat(batches.flatten().sorted()).isEqualTo(keys)
    }

    private fun storage(properties: ObjectStorageProperties) = ObjectStorage(
        properties = properties,
        name = "TestStorage",
        notConfigured = CommonResult.FAIL,
        failed = CommonResult.SERVICE_ERROR,
    )

    private fun keys(count: Int): List<String> = List(count) { "k${it.toString().padStart(4, '0')}" }

    private fun staticKeyDuration(requested: Duration): Duration =
        ObjectStorageClientFactory.signatureDuration(StaticCredentialsProvider.create(AwsBasicCredentials.create("a", "b")), requested, NOW)

    private fun sessionDuration(expiresIn: Duration, requested: Duration): Duration {
        val credentials = AwsSessionCredentials.builder()
            .accessKeyId("a")
            .secretAccessKey("b")
            .sessionToken("t")
            .expirationTime(NOW.plus(expiresIn))
            .build()

        return ObjectStorageClientFactory.signatureDuration(StaticCredentialsProvider.create(credentials), requested, NOW)
    }

    /** 가짜 S3를 가리키는 저장소 설정 */
    private data class TestProperties(
        override val endpoint: String,
        override val presignEndpoint: String = "",
        override val region: String = "us-east-1",
        override val bucket: String = "test-bucket",
        override val accessKey: String = "test-access-key",
        override val secretKey: String = "test-secret-key",
        override val pathStyle: Boolean = true,
        override val allowDefaultCredentials: Boolean = false,
        override val apiCallTimeout: Duration = Duration.ofSeconds(60),
        override val apiCallAttemptTimeout: Duration = Duration.ofSeconds(30),
    ) : ObjectStorageProperties

    /** 가짜 S3가 돌려줄 응답 */
    private data class PlannedResponse(
        val status: Int,
        val body: String,
    )

    /** 삭제 요청마다 받은 키를 기록하고 키 묶음에 맞춰 정해 둔 응답을 돌려주는 가짜 S3 */
    private class FakeS3 : AutoCloseable {

        val batches = CopyOnWriteArrayList<List<String>>()

        @Volatile
        private var plan: (List<String>) -> PlannedResponse = { DELETE_OK }
        private val server = HttpServer.create(InetSocketAddress(InetAddress.getByName(LOCALHOST), 0), 0).apply {
            createContext("/") { answer(it) }
            start()
        }
        val url = "http://$LOCALHOST:${server.address.port}"

        fun respond(plan: (List<String>) -> PlannedResponse) {
            this.plan = plan
        }

        private fun answer(exchange: HttpExchange) {
            exchange.use {
                val received = it.requestBody.readAllBytes().decodeToString()
                val batch = KEY_ELEMENT.findAll(received).map { key -> key.groupValues[1] }.toList()
                batches.add(batch)
                val response = plan(batch)
                val bytes = response.body.toByteArray()
                it.sendResponseHeaders(response.status, if (bytes.isEmpty()) -1 else bytes.size.toLong())
                if (bytes.isNotEmpty()) it.responseBody.write(bytes)
            }
        }

        override fun close() = server.stop(0)
    }

    companion object {

        private const val LOCALHOST = "127.0.0.1"
        private const val MAX_KEYS_PER_REQUEST = 1000
        private const val DELETE_DENIED =
            "<DeleteResult><Error><Key>k0000</Key><Code>AccessDenied</Code><Message>denied</Message></Error></DeleteResult>"
        private val DELETE_OK = PlannedResponse(200, "<DeleteResult></DeleteResult>")
        private val KEY_ELEMENT = Regex("<Key>(.*?)</Key>")
        private val NOW: Instant = Instant.parse("2026-01-01T00:00:00Z")
        private val TOO_SHORT = listOf(Duration.ZERO, Duration.ofSeconds(-1), Duration.ofDays(-1), Duration.ofMillis(500))
        private val TOO_LONG = listOf(Duration.ofDays(7).plusSeconds(1), Duration.ofDays(30))
        private val IN_RANGE = listOf(Duration.ofSeconds(1), Duration.ofMinutes(10), Duration.ofDays(7))
    }
}
