package com.media.bus.campaign.storage

import com.media.bus.campaign.result.CampaignResult
import com.media.bus.common.exceptions.BusinessException
import com.media.bus.common.exceptions.ServiceException
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.springframework.transaction.support.TransactionSynchronization
import org.springframework.transaction.support.TransactionSynchronizationManager
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.URI
import java.net.URLDecoder
import java.time.Duration
import java.time.OffsetDateTime
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class CampaignStorageTest {

    private val deleted = CopyOnWriteArrayList<List<String>>()
    private val deletedSignal = CountDownLatch(1)
    private val s3 = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0).apply {
        createContext("/") { recordDeletion(it) }
        start()
    }
    private val properties = CampaignStorageProperties(
        endpoint = "http://127.0.0.1:${s3.address.port}",
        bucket = "test-campaign",
        accessKey = "test-access-key",
        secretKey = "test-secret-key",
        region = "us-east-1",
        pathStyle = true,
        apiCallTimeout = Duration.ofSeconds(10),
        apiCallAttemptTimeout = Duration.ofSeconds(5),
    )

    private fun storage(properties: CampaignStorageProperties) = CampaignStorage(properties)

    /** 삭제 요청 하나에 담긴 키를 요청 단위로 모은다 */
    private fun recordDeletion(exchange: HttpExchange) {
        exchange.use {
            val body = it.requestBody.readAllBytes().decodeToString()
            deleted.add(KEY_ELEMENT.findAll(body).map { key -> key.groupValues[1] }.toList())
            val response = "<DeleteResult></DeleteResult>".toByteArray()
            it.sendResponseHeaders(200, response.size.toLong())
            it.responseBody.write(response)
            deletedSignal.countDown()
        }
    }

    private fun query(url: String): Map<String, String> = URI.create(url).rawQuery.split('&').associate {
        it.substringBefore('=') to URLDecoder.decode(it.substringAfter('='), Charsets.UTF_8)
    }

    @BeforeEach
    fun startSynchronization() {
        TransactionSynchronizationManager.initSynchronization()
    }

    @AfterEach
    fun clearSynchronization() {
        TransactionSynchronizationManager.clearSynchronization()
        s3.stop(0)
    }

    @Test
    fun `presigned GET은 설정이 길어도 5분을 넘지 않는다`() {
        val before = OffsetDateTime.now()

        val download = storage(properties.copy(downloadExpiry = Duration.ofHours(1))).presignDownload("reports/a.html", null)

        assertThat(query(download.url).getValue("X-Amz-Expires").toLong()).isLessThanOrEqualTo(300)
        assertThat(download.expiresAt).isBeforeOrEqualTo(before.plusMinutes(5).plusSeconds(1))
    }

    @Test
    fun `presigned GET 만료가 0이거나 음수면 5분을 쓰고 더 짧으면 그대로 쓴다`() {
        assertThat(storage(properties.copy(downloadExpiry = Duration.ZERO)).downloadExpiry()).isEqualTo(Duration.ofMinutes(5))
        assertThat(storage(properties.copy(downloadExpiry = Duration.ofSeconds(-1))).downloadExpiry()).isEqualTo(Duration.ofMinutes(5))
        assertThat(storage(properties.copy(downloadExpiry = Duration.ofMinutes(2))).downloadExpiry()).isEqualTo(Duration.ofMinutes(2))
    }

    @Test
    fun `파일 이름을 주면 첨부로 내려받는 GET URL을 만든다`() {
        val download = storage(properties).presignDownload("reports/a.html", "bundle-1.html")

        assertThat(query(download.url).getValue("response-content-disposition")).startsWith("attachment;").contains("bundle-1.html")
        assertThat(query(storage(properties).presignDownload("creative/a.png", null).url)).doesNotContainKey("response-content-disposition")
    }

    @Test
    fun `presigned PUT은 Content-Type과 Content-Length를 서명 헤더에 넣어 형식과 크기를 고정한다`() {
        val upload = storage(properties).presignUpload("creative/test.png", "image/png", 1234)

        assertThat(query(upload.url).getValue("X-Amz-SignedHeaders").split(';')).contains("content-length", "content-type", "host")
        assertThat(upload.headers).containsEntry("Content-Type", "image/png")
    }

    @Test
    fun `presigned PUT은 업로드 접두사 밖 키를 거절한다`() {
        val storage = storage(properties)

        listOf("reports/a.html", "raw/a.zip", "creative/", "creative/../jobs/a.json", "creative//a.png", "a.png").forEach { key ->
            assertThat(assertThrows<ServiceException> { storage.presignUpload(key, "image/png", 10) }.result)
                .`as`(key)
                .isEqualTo(CampaignResult.STORAGE_INVALID_KEY)
        }
    }

    @Test
    fun `presigned PUT은 크기가 1바이트 미만이거나 상한을 넘으면 거절한다`() {
        val storage = storage(properties.copy(maxUploadBytes = 100))

        listOf(0L, -1L, 101L).forEach { size ->
            assertThat(assertThrows<BusinessException> { storage.presignUpload("creative/a.png", "image/png", size) }.result)
                .`as`(size.toString())
                .isEqualTo(CampaignResult.UPLOAD_SIZE_OUT_OF_RANGE)
        }
        assertThat(storage.presignUpload("creative/a.png", "image/png", 100).url).contains("creative/a.png")
    }

    @Test
    fun `설정이 없으면 저장소를 부르지 않고 거절한다`() {
        val empty = storage(CampaignStorageProperties())
        val localWithoutKeys = storage(properties.copy(accessKey = "", secretKey = "", allowDefaultCredentials = false))

        assertThat(assertThrows<ServiceException> { localWithoutKeys.head("a") }.result).isEqualTo(CampaignResult.STORAGE_NOT_CONFIGURED)

        assertThat(assertThrows<ServiceException> { empty.presignDownload("a", null) }.result).isEqualTo(CampaignResult.STORAGE_NOT_CONFIGURED)
        assertThat(assertThrows<ServiceException> { empty.head("a") }.result).isEqualTo(CampaignResult.STORAGE_NOT_CONFIGURED)
    }

    @Test
    fun `범위 읽기는 1MB를 넘거나 음수 위치를 거절한다`() {
        val storage = storage(properties)

        assertThat(assertThrows<ServiceException> { storage.readRange("a", 0, CampaignStorage.MAX_RANGE_BYTES + 1) }.result)
            .isEqualTo(CampaignResult.STORAGE_INVALID_RANGE)
        assertThat(assertThrows<ServiceException> { storage.readRange("a", -1, 10) }.result).isEqualTo(CampaignResult.STORAGE_INVALID_RANGE)
        assertThat(assertThrows<ServiceException> { storage.readRange("a", 0, 0) }.result).isEqualTo(CampaignResult.STORAGE_INVALID_RANGE)
    }

    @Test
    fun `커밋 뒤에만 삭제를 실행한다`() {
        storage(properties).deleteAfterCommit(listOf("a.png", "a.png", " "))

        assertThat(deleted).isEmpty()
        TransactionSynchronizationManager.getSynchronizations().forEach { it.afterCommit() }

        assertThat(deletedSignal.await(10, TimeUnit.SECONDS)).isTrue()
        assertThat(deleted).containsExactly(listOf("a.png"))
    }

    @Test
    fun `롤백되면 삭제를 실행하지 않는다`() {
        storage(properties).deleteAfterCommit(listOf("a.png"))

        TransactionSynchronizationManager.getSynchronizations().forEach { it.afterCompletion(TransactionSynchronization.STATUS_ROLLED_BACK) }

        assertThat(deletedSignal.await(300, TimeUnit.MILLISECONDS)).isFalse()
        assertThat(deleted).isEmpty()
    }

    private companion object {

        val KEY_ELEMENT = Regex("<Key>(.*?)</Key>")
    }
}
