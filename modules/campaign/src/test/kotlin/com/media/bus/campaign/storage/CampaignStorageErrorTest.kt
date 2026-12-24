package com.media.bus.campaign.storage

import com.media.bus.campaign.result.CampaignResult
import com.media.bus.common.exceptions.ServiceException
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatCode
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.springframework.transaction.TransactionDefinition
import org.springframework.transaction.support.AbstractPlatformTransactionManager
import org.springframework.transaction.support.DefaultTransactionStatus
import org.springframework.transaction.support.TransactionTemplate
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.time.Duration
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** 가짜 S3 응답별 비공개 저장소 동작과 업로드 접두사 검사 */
@DisplayName("비공개 저장소 오류 응답·삭제 시점·업로드 접두사")
class CampaignStorageErrorTest {

    private val s3 = FakeS3()
    private val properties = CampaignStorageProperties(
        endpoint = s3.url,
        region = "us-east-1",
        bucket = "test-campaign",
        accessKey = "test-access-key",
        secretKey = "test-secret-key",
        pathStyle = true,
        allowDefaultCredentials = false,
        apiCallTimeout = Duration.ofSeconds(10),
        apiCallAttemptTimeout = Duration.ofSeconds(5),
    )
    private val storage = CampaignStorage(properties)
    private val notConfigured = listOf(
        properties.copy(endpoint = ""),
        properties.copy(bucket = ""),
        properties.copy(secretKey = ""),
    ).map { CampaignStorage(it) }

    @AfterEach
    fun stopServer() {
        s3.close()
    }

    @Test
    fun `객체가 있으면 HEAD 한 번으로 크기와 형식을 돌려준다`() {
        s3.respond(200, headers = mapOf("Content-Length" to "4096", "Content-Type" to "image/png"))

        assertThat(storage.head("creative/a.png")).isEqualTo(StoredObject(contentLength = 4096, contentType = "image/png"))
        assertThat(s3.requests.map { "${it.method} ${it.path}" }).containsExactly("HEAD /test-campaign/creative/a.png")
    }

    @Test
    fun `객체가 없으면 HEAD는 null이다`() {
        s3.respond(404)

        assertThat(storage.head("creative/a.png")).isNull()
        assertThat(s3.requests).hasSize(1)
    }

    @Test
    fun `HEAD가 403이나 500이면 저장소 오류로 바꾼다`() {
        listOf(403, 500).forEach { status ->
            val before = s3.requests.size
            s3.respond(status)

            assertStorageError { storage.head("creative/a.png") }
            assertThat(s3.requests.size).isGreaterThan(before)
        }
    }

    @Test
    fun `저장소에 연결하지 못하면 HEAD와 범위 읽기를 저장소 오류로 바꾼다`() {
        val unreachable = CampaignStorage(properties.copy(endpoint = closedPortUrl()))

        assertStorageError { unreachable.head("creative/a.png") }
        assertStorageError { unreachable.readRange("creative/a.png", 0, 10) }
    }

    @Test
    fun `범위 읽기는 끝을 포함하는 Range로 요청하고 받은 바이트를 돌려준다`() {
        val bytes = ByteArray(10) { (it * 25).toByte() }
        s3.respond(206, bytes, mapOf("Content-Range" to "bytes 5-14/4096"))

        assertThat(storage.readRange("creative/a.png", 5, 10)).isEqualTo(bytes)
        assertThat(s3.requests.map { "${it.method} ${it.path} ${it.range}" })
            .containsExactly("GET /test-campaign/creative/a.png bytes=5-14")
    }

    @Test
    fun `범위 읽기에서 객체가 없으면 null이다`() {
        s3.respond(404, errorBody("NoSuchKey"))

        assertThat(storage.readRange("creative/a.png", 0, 10)).isNull()
        assertThat(s3.requests).hasSize(1)
    }

    @Test
    fun `오류 코드 없는 404도 범위 읽기는 null이다`() {
        s3.respond(404)

        assertThat(storage.readRange("creative/a.png", 0, 10)).isNull()
        assertThat(s3.requests).hasSize(1)
    }

    @Test
    fun `시작 위치가 객체 끝을 넘어 416이면 빈 배열이다`() {
        s3.respond(416, errorBody("InvalidRange"))

        assertThat(storage.readRange("creative/a.png", 9999, 10)).isNotNull().isEmpty()
        assertThat(s3.requests).hasSize(1)
    }

    @Test
    fun `범위 읽기가 403이나 500이면 저장소 오류로 바꾼다`() {
        listOf(403 to "AccessDenied", 500 to "InternalError").forEach { (status, code) ->
            val before = s3.requests.size
            s3.respond(status, errorBody(code))

            assertStorageError { storage.readRange("creative/a.png", 0, 10) }
            assertThat(s3.requests.size).isGreaterThan(before)
        }
    }

    @Test
    fun `트랜잭션 밖에서는 중복과 빈 키를 뺀 삭제 요청을 바로 보낸다`() {
        s3.respond(200, DELETE_OK)

        storage.deleteAfterCommit(listOf("creative/a.png", "", "creative/b.png", " ", "creative/a.png"))

        assertThat(s3.requests).hasSize(1)
        assertDeleteRequest(s3.requests.first(), "creative/a.png", "creative/b.png")
    }

    @Test
    fun `지울 키가 빈 값뿐이면 요청을 보내지 않는다`() {
        storage.deleteAfterCommit(listOf("", " "))

        assertThat(s3.arrivedWithin(QUIET_MILLIS)).isFalse()
    }

    @Test
    fun `트랜잭션 안에서는 커밋된 뒤에만 중복과 빈 키를 뺀 삭제 요청을 보낸다`() {
        s3.respond(200, DELETE_OK)

        transaction().executeWithoutResult {
            storage.deleteAfterCommit(listOf("creative/a.png", "", "creative/b.png", " ", "creative/a.png"))

            assertThat(s3.arrivedWithin(QUIET_MILLIS)).isFalse()
        }

        assertThat(s3.arrivedWithin(ARRIVAL_MILLIS)).isTrue()
        assertThat(s3.requests).hasSize(1)
        assertDeleteRequest(s3.requests.first(), "creative/a.png", "creative/b.png")
    }

    @Test
    fun `롤백되면 삭제 요청을 보내지 않는다`() {
        transaction().executeWithoutResult { status ->
            storage.deleteAfterCommit(listOf("creative/a.png"))
            status.setRollbackOnly()
        }

        assertThat(s3.arrivedWithin(QUIET_MILLIS)).isFalse()
    }

    @Test
    fun `삭제 응답에 거절된 키가 있어도 예외를 내보내지 않는다`() {
        s3.respond(200, DELETE_DENIED)

        assertThatCode { storage.deleteAfterCommit(listOf("creative/a.png")) }.doesNotThrowAnyException()
        assertThat(s3.requests).hasSize(1)
    }

    @Test
    fun `삭제가 403이나 500이어도 예외를 내보내지 않는다`() {
        listOf(403, 500).forEach { status ->
            val before = s3.requests.size
            s3.respond(status)

            assertThatCode { storage.deleteAfterCommit(listOf("creative/a.png")) }.doesNotThrowAnyException()
            assertThat(s3.requests.size).isGreaterThan(before)
        }
    }

    @Test
    fun `삭제할 때 저장소에 연결하지 못해도 예외를 내보내지 않는다`() {
        val unreachable = CampaignStorage(properties.copy(endpoint = closedPortUrl()))

        assertThatCode { unreachable.deleteAfterCommit(listOf("creative/a.png")) }.doesNotThrowAnyException()
    }

    @Test
    fun `설정이 없으면 삭제는 예외도 요청도 없이 끝난다`() {
        notConfigured.forEach { storage ->
            assertThatCode { storage.deleteAfterCommit(listOf("creative/a.png")) }.doesNotThrowAnyException()
            assertThatCode {
                transaction().executeWithoutResult { storage.deleteAfterCommit(listOf("creative/a.png")) }
            }.doesNotThrowAnyException()
        }

        assertThat(s3.arrivedWithin(QUIET_MILLIS)).isFalse()
    }

    @Test
    fun `형식과 크기가 정상이어도 업로드 접두사 밖이거나 경로를 벗어나는 키는 거절한다`() {
        assertThat(storage.presignUpload("creative/a.png", "image/png", 10).url)
            .startsWith("${s3.url}/test-campaign/creative/a.png?")

        listOf(
            "",
            "a.png",
            "/creative/a.png",
            "Creative/a.png",
            "creative",
            "creative/",
            "creative-old/a.png",
            "raw/a.png",
            "normalized/a.png",
            "jobs/a.json",
            "reports/a.html",
            "results/a.json",
            "reports/creative/a.png",
            "creative/../reports/a.html",
            "creative/a/..",
            "creative//a.png",
            "creative/a//b.png",
        ).forEach { key ->
            assertThat(assertThrows<ServiceException> { storage.presignUpload(key, "image/png", 10) }.result)
                .`as`(key)
                .isEqualTo(CampaignResult.STORAGE_INVALID_KEY)
        }

        assertThat(s3.requests).isEmpty()
    }

    @Test
    fun `접두사 검사를 비켜 갈 수 있는 저장소 타입을 공개 멤버로 내보내지 않는다`() {
        val exposed = listOf(CampaignStorage::class, CampaignStorage.Companion::class, PresignedUrl::class, StoredObject::class)
            .map { it.java }
            .flatMap { type ->
                type.constructors.map { it.toGenericString() } +
                    type.methods.filterNot { it.isSynthetic }.map { it.toGenericString() } +
                    type.fields.map { it.toGenericString() }
            }

        assertThat(exposed).anyMatch { "presignUpload" in it }
        assertThat(exposed).noneMatch { "software.amazon.awssdk" in it || "com.media.bus.common.storage" in it }
    }

    @Test
    fun `설정이 없으면 모든 공개 호출을 요청 없이 거절한다`() {
        val calls = listOf<(CampaignStorage) -> Any?>(
            { it.presignUpload("creative/a.png", "image/png", 10) },
            { it.presignDownload("reports/a.html", null) },
            { it.head("creative/a.png") },
            { it.readRange("creative/a.png", 0, 10) },
        )

        notConfigured.forEach { storage ->
            calls.forEach { call ->
                assertThat(assertThrows<ServiceException> { call(storage) }.result).isEqualTo(CampaignResult.STORAGE_NOT_CONFIGURED)
            }
        }

        assertThat(s3.requests).isEmpty()
    }

    private fun assertStorageError(block: () -> Unit) {
        val thrown = assertThrows<ServiceException> { block() }

        assertThat(thrown.result).isEqualTo(CampaignResult.STORAGE_ERROR)
        assertThat(thrown.cause).isNotNull()
    }

    private fun assertDeleteRequest(request: ReceivedRequest, vararg keys: String) {
        assertThat(request.method).isEqualTo("POST")
        assertThat(request.path.trimEnd('/')).isEqualTo("/test-campaign")
        assertThat(request.query).startsWith("delete")
        assertThat(KEY_ELEMENT.findAll(request.body).map { it.groupValues[1] }.toList()).containsExactlyInAnyOrder(*keys)
    }

    private fun errorBody(code: String): ByteArray = "<Error><Code>$code</Code><Message>test</Message></Error>".toByteArray()

    private fun closedPortUrl(): String {
        val port = ServerSocket(0, 1, InetAddress.getByName(LOCALHOST)).use { it.localPort }

        return "http://$LOCALHOST:$port"
    }

    private fun transaction(): TransactionTemplate = TransactionTemplate(NoResourceTransactionManager())

    /** 자원 없이 커밋·롤백 동기화만 실행하는 트랜잭션 관리자 */
    private class NoResourceTransactionManager : AbstractPlatformTransactionManager() {

        override fun doGetTransaction(): Any = Any()

        override fun doBegin(transaction: Any, definition: TransactionDefinition) = Unit

        override fun doCommit(status: DefaultTransactionStatus) = Unit

        override fun doRollback(status: DefaultTransactionStatus) = Unit
    }

    /** 가짜 S3가 받은 요청 */
    private data class ReceivedRequest(
        val method: String,
        val path: String,
        val query: String?,
        val range: String?,
        val body: String,
    )

    /** 가짜 S3가 돌려줄 응답 */
    private class PlannedResponse(
        val status: Int,
        val body: ByteArray,
        val headers: Map<String, String>,
    )

    /** 정해 둔 응답을 돌려주고 받은 요청을 기록하는 가짜 S3 */
    private class FakeS3 : AutoCloseable {

        val requests = CopyOnWriteArrayList<ReceivedRequest>()
        private val arrived = CountDownLatch(1)

        @Volatile
        private var planned = PlannedResponse(200, ByteArray(0), emptyMap())
        private val server = HttpServer.create(InetSocketAddress(InetAddress.getByName(LOCALHOST), 0), 0).apply {
            createContext("/") { answer(it) }
            start()
        }
        val url = "http://$LOCALHOST:${server.address.port}"

        fun respond(
            status: Int,
            body: ByteArray = ByteArray(0),
            headers: Map<String, String> = emptyMap(),
        ) {
            planned = PlannedResponse(status, body, headers)
        }

        fun arrivedWithin(millis: Long): Boolean = arrived.await(millis, TimeUnit.MILLISECONDS)

        private fun answer(exchange: HttpExchange) {
            exchange.use {
                val received = it.requestBody.readAllBytes().decodeToString()
                val range = it.requestHeaders.getFirst("Range")
                requests.add(ReceivedRequest(it.requestMethod, it.requestURI.path, it.requestURI.rawQuery, range, received))
                arrived.countDown()
                val response = planned
                response.headers.forEach { (name, value) -> it.responseHeaders.add(name, value) }
                it.sendResponseHeaders(response.status, if (response.body.isEmpty()) -1 else response.body.size.toLong())
                if (response.body.isNotEmpty()) it.responseBody.write(response.body)
            }
        }

        override fun close() = server.stop(0)
    }

    companion object {

        private const val LOCALHOST = "127.0.0.1"
        private const val QUIET_MILLIS = 300L
        private const val ARRIVAL_MILLIS = 10_000L
        private val DELETE_OK = "<DeleteResult></DeleteResult>".toByteArray()
        private val DELETE_DENIED =
            "<DeleteResult><Error><Key>creative/a.png</Key><Code>AccessDenied</Code><Message>denied</Message></Error></DeleteResult>"
                .toByteArray()
        private val KEY_ELEMENT = Regex("<Key>(.*?)</Key>")
    }
}
