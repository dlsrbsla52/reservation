package com.media.bus.content.storage

import com.media.bus.common.exceptions.ServiceException
import com.media.bus.content.result.ContentResult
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
import java.net.URI
import java.net.URLDecoder
import java.time.Duration
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** 가짜 S3 응답별 이미지 저장소 동작 */
@DisplayName("이미지 저장소 오류 응답과 삭제 시점")
class ContentStorageErrorTest {

    private val s3 = FakeS3()
    private val properties = ContentStorageProperties(
        endpoint = s3.url,
        region = "us-east-1",
        bucket = "test-images",
        accessKey = "test-access-key",
        secretKey = "test-secret-key",
        publicBaseUrl = "https://img.example.test",
        pathStyle = true,
        allowDefaultCredentials = false,
        apiCallTimeout = Duration.ofSeconds(10),
        apiCallAttemptTimeout = Duration.ofSeconds(5),
    )
    private val storage = ContentStorage(properties)
    private val notConfigured = listOf(
        properties.copy(endpoint = ""),
        properties.copy(bucket = ""),
        properties.copy(secretKey = ""),
        properties.copy(publicBaseUrl = ""),
    ).map { ContentStorage(it) }

    @AfterEach
    fun stopServer() {
        s3.close()
    }

    @Test
    fun `객체가 있으면 HEAD 한 번으로 true를 돌려준다`() {
        s3.respond(200)

        assertThat(storage.exists("portfolio/a.webp")).isTrue()
        assertThat(s3.requests.map { "${it.method} ${it.path}" }).containsExactly("HEAD /test-images/portfolio/a.webp")
    }

    @Test
    fun `객체가 없으면 false를 돌려준다`() {
        s3.respond(404)

        assertThat(storage.exists("portfolio/a.webp")).isFalse()
        assertThat(s3.requests).hasSize(1)
    }

    @Test
    fun `존재 확인이 403이면 없는 것으로 보지 않고 저장소 오류로 바꾼다`() {
        s3.respond(403)

        assertStorageError { storage.exists("portfolio/a.webp") }
        assertThat(s3.requests).isNotEmpty()
    }

    @Test
    fun `존재 확인이 500이면 저장소 오류로 바꾼다`() {
        s3.respond(500)

        assertStorageError { storage.exists("portfolio/a.webp") }
        assertThat(s3.requests).isNotEmpty()
    }

    @Test
    fun `저장소에 연결하지 못하면 저장소 오류로 바꾼다`() {
        val unreachable = ContentStorage(properties.copy(endpoint = closedPortUrl()))

        assertStorageError { unreachable.exists("portfolio/a.webp") }
    }

    @Test
    fun `설정이 없으면 존재 확인과 업로드 URL 발급을 요청 없이 거절한다`() {
        notConfigured.forEach { storage ->
            assertThat(assertThrows<ServiceException> { storage.exists("portfolio/a.webp") }.result)
                .isEqualTo(ContentResult.STORAGE_NOT_CONFIGURED)
            assertThat(assertThrows<ServiceException> { storage.presignUpload("portfolio/a.webp", "image/webp", 10) }.result)
                .isEqualTo(ContentResult.STORAGE_NOT_CONFIGURED)
        }

        assertThat(s3.requests).isEmpty()
    }

    @Test
    fun `트랜잭션 밖에서는 중복과 빈 키를 뺀 삭제 요청을 바로 보낸다`() {
        s3.respond(200, DELETE_OK)

        storage.deleteAfterCommit(listOf("a.webp", "", "b.webp", " ", "a.webp"))

        assertThat(s3.requests).hasSize(1)
        assertDeleteRequest(s3.requests.first(), "a.webp", "b.webp")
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
            storage.deleteAfterCommit(listOf("a.webp", "", "b.webp", " ", "a.webp"))

            assertThat(s3.arrivedWithin(QUIET_MILLIS)).isFalse()
        }

        assertThat(s3.arrivedWithin(ARRIVAL_MILLIS)).isTrue()
        assertThat(s3.requests).hasSize(1)
        assertDeleteRequest(s3.requests.first(), "a.webp", "b.webp")
    }

    @Test
    fun `롤백되면 삭제 요청을 보내지 않는다`() {
        transaction().executeWithoutResult { status ->
            storage.deleteAfterCommit(listOf("a.webp"))
            status.setRollbackOnly()
        }

        assertThat(s3.arrivedWithin(QUIET_MILLIS)).isFalse()
    }

    @Test
    fun `삭제 응답에 거절된 키가 있어도 예외를 내보내지 않는다`() {
        s3.respond(200, DELETE_DENIED)

        assertThatCode { storage.deleteAfterCommit(listOf("a.webp")) }.doesNotThrowAnyException()
        assertThat(s3.requests).hasSize(1)
    }

    @Test
    fun `삭제가 403이나 500이어도 예외를 내보내지 않는다`() {
        listOf(403, 500).forEach { status ->
            val before = s3.requests.size
            s3.respond(status)

            assertThatCode { storage.deleteAfterCommit(listOf("a.webp")) }.doesNotThrowAnyException()
            assertThat(s3.requests.size).isGreaterThan(before)
        }
    }

    @Test
    fun `삭제할 때 저장소에 연결하지 못해도 예외를 내보내지 않는다`() {
        val unreachable = ContentStorage(properties.copy(endpoint = closedPortUrl()))

        assertThatCode { unreachable.deleteAfterCommit(listOf("a.webp")) }.doesNotThrowAnyException()
    }

    @Test
    fun `설정이 없으면 삭제는 예외도 요청도 없이 끝난다`() {
        notConfigured.forEach { storage ->
            assertThatCode { storage.deleteAfterCommit(listOf("a.webp")) }.doesNotThrowAnyException()
            assertThatCode {
                transaction().executeWithoutResult { storage.deleteAfterCommit(listOf("a.webp")) }
            }.doesNotThrowAnyException()
        }

        assertThat(s3.arrivedWithin(QUIET_MILLIS)).isFalse()
    }

    @Test
    fun `업로드 URL은 형식과 크기를 서명해 다른 값이면 서명이 달라진다`() {
        val signed = generateSequence {
            listOf("image/webp" to 1234L, "image/webp" to 1234L, "image/webp" to 1235L, "image/png" to 1234L)
                .map { (type, size) -> query(storage.presignUpload("portfolio/a.webp", type, size).url) }
        }.take(20).first { urls -> urls.map { it.getValue("X-Amz-Date") }.distinct().size == 1 }
        val signatures = signed.map { it.getValue("X-Amz-Signature") }

        assertThat(signed.first().getValue("X-Amz-SignedHeaders").split(';')).contains("content-length", "content-type", "host")
        assertThat(signatures[1]).isEqualTo(signatures[0])
        assertThat(signatures[2]).isNotEqualTo(signatures[0])
        assertThat(signatures[3]).isNotEqualTo(signatures[0])
    }

    @Test
    fun `업로드 URL은 저장소를 부르지 않고 만료 시각을 설정에 맞춰 서울 시각으로 준다`() {
        val expiry = Duration.ofMinutes(7)
        val before = OffsetDateTime.now()

        val upload = ContentStorage(properties.copy(uploadExpiry = expiry)).presignUpload("portfolio/a.webp", "image/webp", 1234)

        val after = OffsetDateTime.now()
        assertThat(upload.url).startsWith("${s3.url}/test-images/portfolio/a.webp?")
        assertThat(upload.headers).isEqualTo(mapOf("Content-Type" to "image/webp"))
        assertThat(query(upload.url).getValue("X-Amz-Expires").toLong()).isBetween(expiry.toSeconds() - 1, expiry.toSeconds())
        assertThat(upload.expiresAt).isBetween(before.plus(expiry).minusSeconds(1), after.plus(expiry).plusSeconds(1))
        assertThat(upload.expiresAt.offset).isEqualTo(ZoneOffset.ofHours(9))
        assertThat(s3.requests).isEmpty()
    }

    @Test
    fun `공개 URL은 공개 주소 끝 슬래시와 상관없이 슬래시 하나로 키를 붙인다`() {
        listOf("https://img.example.test", "https://img.example.test/", "https://img.example.test//").forEach { baseUrl ->
            assertThat(ContentStorage(properties.copy(publicBaseUrl = baseUrl)).publicUrl("portfolio/a.webp"))
                .isEqualTo("https://img.example.test/portfolio/a.webp")
        }
    }

    @Test
    fun `공개 주소가 없으면 공개 URL은 키 그대로다`() {
        assertThat(ContentStorage(properties.copy(publicBaseUrl = "")).publicUrl("portfolio/a.webp")).isEqualTo("portfolio/a.webp")
        assertThat(ContentStorage(ContentStorageProperties()).publicUrl("portfolio/a.webp")).isEqualTo("portfolio/a.webp")
    }

    private fun assertStorageError(block: () -> Unit) {
        val thrown = assertThrows<ServiceException> { block() }

        assertThat(thrown.result).isEqualTo(ContentResult.STORAGE_ERROR)
        assertThat(thrown.cause).isNotNull()
    }

    private fun assertDeleteRequest(request: ReceivedRequest, vararg keys: String) {
        assertThat(request.method).isEqualTo("POST")
        assertThat(request.path.trimEnd('/')).isEqualTo("/test-images")
        assertThat(request.query).startsWith("delete")
        assertThat(KEY_ELEMENT.findAll(request.body).map { it.groupValues[1] }.toList()).containsExactlyInAnyOrder(*keys)
    }

    private fun query(url: String): Map<String, String> = URI.create(url).rawQuery.split('&').associate {
        it.substringBefore('=') to URLDecoder.decode(it.substringAfter('='), Charsets.UTF_8)
    }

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
        val body: String,
    )

    /** 정해 둔 상태와 본문으로 답하고 받은 요청을 기록하는 가짜 S3 */
    private class FakeS3 : AutoCloseable {

        val requests = CopyOnWriteArrayList<ReceivedRequest>()
        private val arrived = CountDownLatch(1)

        @Volatile
        private var status = 200

        @Volatile
        private var body = ""
        private val server = HttpServer.create(InetSocketAddress(InetAddress.getByName(LOCALHOST), 0), 0).apply {
            createContext("/") { answer(it) }
            start()
        }
        val url = "http://$LOCALHOST:${server.address.port}"

        fun respond(status: Int, body: String = "") {
            this.status = status
            this.body = body
        }

        fun arrivedWithin(millis: Long): Boolean = arrived.await(millis, TimeUnit.MILLISECONDS)

        private fun answer(exchange: HttpExchange) {
            exchange.use {
                val received = it.requestBody.readAllBytes().decodeToString()
                requests.add(ReceivedRequest(it.requestMethod, it.requestURI.path, it.requestURI.rawQuery, received))
                arrived.countDown()
                val bytes = body.toByteArray()
                it.responseHeaders.add("Content-Type", "application/xml")
                it.sendResponseHeaders(status, if (bytes.isEmpty()) -1 else bytes.size.toLong())
                if (bytes.isNotEmpty()) it.responseBody.write(bytes)
            }
        }

        override fun close() = server.stop(0)
    }

    companion object {

        private const val LOCALHOST = "127.0.0.1"
        private const val QUIET_MILLIS = 300L
        private const val ARRIVAL_MILLIS = 10_000L
        private const val DELETE_OK = "<DeleteResult></DeleteResult>"
        private const val DELETE_DENIED =
            "<DeleteResult><Error><Key>a.webp</Key><Code>AccessDenied</Code><Message>denied</Message></Error></DeleteResult>"
        private val KEY_ELEMENT = Regex("<Key>(.*?)</Key>")
    }
}
