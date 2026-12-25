package com.media.bus.campaign.storage

import com.media.bus.common.exceptions.ServiceException
import com.media.bus.common.storage.ObjectStorageClientFactory
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable
import software.amazon.awssdk.services.s3.S3Client
import software.amazon.awssdk.services.s3.model.CreateBucketRequest
import software.amazon.awssdk.services.s3.model.DeleteBucketRequest
import software.amazon.awssdk.services.s3.model.DeleteObjectRequest
import software.amazon.awssdk.services.s3.model.ListObjectsV2Request
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.util.*

/** 실제 S3 호환 저장소(일회용 RustFS)에서 비공개 버킷 접근 흐름 확인 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@EnabledIfEnvironmentVariable(named = "CAMPAIGN_STORAGE_IT_ENDPOINT", matches = ".+")
@DisplayName("비공개 저장소 RustFS 통합 검증")
class CampaignStorageRustFsIT {

    private val endpoint = System.getenv("CAMPAIGN_STORAGE_IT_ENDPOINT").trimEnd('/')
    private val properties = CampaignStorageProperties(
        endpoint = endpoint,
        region = "us-east-1",
        bucket = "campaign-it-${UUID.randomUUID()}",
        accessKey = System.getenv("CAMPAIGN_STORAGE_IT_ACCESS_KEY") ?: "it-access-key",
        secretKey = System.getenv("CAMPAIGN_STORAGE_IT_SECRET_KEY") ?: "it-secret-key",
        pathStyle = true,
    )
    private val storage = CampaignStorage(properties)
    private val admin: S3Client =
        ObjectStorageClientFactory.createClient(properties, ObjectStorageClientFactory.credentialsProvider(properties))
    private val http: HttpClient = HttpClient.newHttpClient()
    private val body = ByteArray(64 * 1024) { (it % 251).toByte() }

    @BeforeAll
    fun createPrivateBucket() {
        admin.createBucket(CreateBucketRequest.builder().bucket(properties.bucket).build())
    }

    @AfterAll
    fun removeBucket() {
        admin.listObjectsV2(ListObjectsV2Request.builder().bucket(properties.bucket).build()).contents().forEach {
            admin.deleteObject(DeleteObjectRequest.builder().bucket(properties.bucket).key(it.key()).build())
        }
        admin.deleteBucket(DeleteBucketRequest.builder().bucket(properties.bucket).build())
        admin.close()
    }

    private fun upload(key: String): PresignedUrl {
        val upload = storage.presignUpload(key, "image/png", body.size.toLong())
        assertThat(put(upload, body)).isEqualTo(200)

        return upload
    }

    /** 발급받은 헤더를 모두 붙여 PUT을 보내고 상태 코드를 돌려준다 */
    private fun put(upload: PresignedUrl, content: ByteArray): Int {
        val request = HttpRequest.newBuilder(URI.create(upload.url)).PUT(HttpRequest.BodyPublishers.ofByteArray(content))
        upload.headers.forEach { (name, value) -> request.header(name, value) }

        return http.send(request.build(), HttpResponse.BodyHandlers.discarding()).statusCode()
    }

    private fun get(url: String): HttpResponse<ByteArray> =
        http.send(HttpRequest.newBuilder(URI.create(url)).GET().build(), HttpResponse.BodyHandlers.ofByteArray())

    @Test
    fun `같은 업로드 URL로 다시 올리면 412이고 처음 내용이 그대로다`() {
        val key = "creative/${UUID.randomUUID()}.png"
        val upload = upload(key)
        val other = body.reversedArray()

        assertThat(other).isNotEqualTo(body)
        assertThat(put(upload, other)).isEqualTo(412)
        assertThat(get(storage.presignDownload(key, null).url).body()).isEqualTo(body)
    }

    @Test
    fun `덮어쓰기 방지 헤더를 빼고 다시 올리면 403이고 처음 내용이 그대로다`() {
        val key = "creative/${UUID.randomUUID()}.png"
        val upload = upload(key)

        assertThat(put(upload.copy(headers = upload.headers - "If-None-Match"), body.reversedArray())).isEqualTo(403)
        assertThat(get(storage.presignDownload(key, null).url).body()).isEqualTo(body)
    }

    @Test
    fun `없는 버킷의 범위 읽기는 객체 없음이 아니라 저장소 오류다`() {
        val missingBucket = CampaignStorage(properties.copy(bucket = "campaign-it-missing-${UUID.randomUUID()}"))

        val thrown = assertThrows<ServiceException> { missingBucket.readRange("creative/a.png", 0, 16) }

        assertThat(thrown.result.code).isEqualTo("G0011")
    }

    @Test
    fun `비공개 객체는 익명 GET이 403이고 presigned GET으로만 읽힌다`() {
        val key = "creative/${UUID.randomUUID()}.png"
        upload(key)

        assertThat(get("$endpoint/${properties.bucket}/$key").statusCode()).isEqualTo(403)

        val signed = get(storage.presignDownload(key, null).url)
        assertThat(signed.statusCode()).isEqualTo(200)
        assertThat(signed.body()).isEqualTo(body)

        val attachment = get(storage.presignDownload(key, "bundle-1.png").url)
        assertThat(attachment.statusCode()).isEqualTo(200)
        assertThat(attachment.headers().firstValue("Content-Disposition").orElse("")).startsWith("attachment")
    }

    @Test
    fun `HEAD와 범위 GET으로 크기와 앞부분을 읽는다`() {
        val key = "creative/${UUID.randomUUID()}.png"
        upload(key)

        val head = storage.head(key)
        assertThat(head?.contentLength).isEqualTo(body.size.toLong())
        assertThat(head?.contentType).isEqualTo("image/png")
        assertThat(storage.readRange(key, 0, 16)).isEqualTo(body.copyOfRange(0, 16))
        assertThat(storage.readRange(key, body.size - 4L, 1024)).isEqualTo(body.copyOfRange(body.size - 4, body.size))
        assertThat(storage.readRange(key, body.size + 10L, 16)).isEmpty()
    }

    @Test
    fun `없는 객체는 HEAD와 범위 GET이 null이다`() {
        val key = "creative/${UUID.randomUUID()}.png"

        assertThat(storage.head(key)).isNull()
        assertThat(storage.readRange(key, 0, 16)).isNull()
    }

    @Test
    fun `트랜잭션 밖에서 삭제하면 바로 지운다`() {
        val key = "creative/${UUID.randomUUID()}.png"
        upload(key)

        storage.deleteAfterCommit(listOf(key))

        assertThat(storage.head(key)).isNull()
    }
}
