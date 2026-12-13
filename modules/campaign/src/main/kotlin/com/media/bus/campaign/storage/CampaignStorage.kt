package com.media.bus.campaign.storage

import com.media.bus.campaign.result.CampaignResult
import com.media.bus.common.exceptions.BusinessException
import com.media.bus.common.exceptions.ServiceException
import com.media.bus.common.logging.MdcContextUtil
import com.media.bus.common.storage.ObjectStorageClientFactory
import org.slf4j.LoggerFactory
import org.springframework.boot.context.properties.EnableConfigurationProperties
import org.springframework.http.ContentDisposition
import org.springframework.stereotype.Component
import org.springframework.transaction.support.TransactionSynchronization
import org.springframework.transaction.support.TransactionSynchronizationManager
import software.amazon.awssdk.core.exception.SdkException
import software.amazon.awssdk.services.s3.S3Client
import software.amazon.awssdk.services.s3.model.Delete
import software.amazon.awssdk.services.s3.model.DeleteObjectsRequest
import software.amazon.awssdk.services.s3.model.GetObjectRequest
import software.amazon.awssdk.services.s3.model.HeadObjectRequest
import software.amazon.awssdk.services.s3.model.NoSuchKeyException
import software.amazon.awssdk.services.s3.model.ObjectIdentifier
import software.amazon.awssdk.services.s3.model.PutObjectRequest
import software.amazon.awssdk.services.s3.model.S3Exception
import software.amazon.awssdk.services.s3.presigner.S3Presigner
import software.amazon.awssdk.services.s3.presigner.model.GetObjectPresignRequest
import software.amazon.awssdk.services.s3.presigner.model.PutObjectPresignRequest
import java.nio.charset.StandardCharsets
import java.time.Duration
import java.time.OffsetDateTime
import java.time.ZoneId

/** 보고서·소재 비공개 버킷 접근. 공개 URL은 만들지 않고 짧은 presigned URL로만 내보낸다 */
@Component
@EnableConfigurationProperties(CampaignStorageProperties::class)
class CampaignStorage(
    private val properties: CampaignStorageProperties,
) {

    private val log = LoggerFactory.getLogger(CampaignStorage::class.java)

    private val credentials by lazy { ObjectStorageClientFactory.credentialsProvider(properties) }

    private val client: S3Client by lazy { ObjectStorageClientFactory.createClient(properties, credentials) }

    private val presigner: S3Presigner by lazy { ObjectStorageClientFactory.createPresigner(properties, credentials) }

    /** 정해진 형식·크기로만 올릴 수 있는 PUT URL을 발급한다. 키는 업로드 접두사 아래만, 크기는 1바이트~`max-upload-bytes`만 받는다. */
    fun presignUpload(
        key: String,
        contentType: String,
        contentLength: Long,
    ): PresignedUrl {
        requireConfigured()

        if (!isUploadKey(key)) {
            log.warn("[CampaignStorage] 업로드 접두사 밖 키: key={}", key)
            throw ServiceException(CampaignResult.STORAGE_INVALID_KEY)
        }

        if (contentLength !in 1..properties.maxUploadBytes) throw BusinessException(CampaignResult.UPLOAD_SIZE_OUT_OF_RANGE)
        val put = PutObjectRequest.builder()
            .bucket(properties.bucket)
            .key(key)
            .contentType(contentType)
            .contentLength(contentLength)
            .build()
        val presigned = storageCall {
            presigner.presignPutObject(
                PutObjectPresignRequest.builder()
                    .signatureDuration(ObjectStorageClientFactory.signatureDuration(credentials, properties.uploadExpiry))
                    .putObjectRequest(put)
                    .build(),
            )
        }

        return PresignedUrl(
            url = presigned.url().toString(),
            headers = mapOf("Content-Type" to contentType),
            expiresAt = OffsetDateTime.ofInstant(presigned.expiration(), SEOUL),
        )
    }

    /** 내려받기·보기용 GET URL을 발급한다. 만료는 설정과 상관없이 5분을 넘지 않는다. 파일 이름을 주면 첨부로 내려받게 한다. */
    fun presignDownload(key: String, downloadFileName: String?): PresignedUrl {
        requireConfigured()
        val get = GetObjectRequest.builder().bucket(properties.bucket).key(key)

        if (downloadFileName != null) {
            get.responseContentDisposition(
                ContentDisposition.attachment().filename(downloadFileName, StandardCharsets.UTF_8).build().toString(),
            )
        }

        val presigned = storageCall {
            presigner.presignGetObject(
                GetObjectPresignRequest.builder()
                    .signatureDuration(ObjectStorageClientFactory.signatureDuration(credentials, downloadExpiry()))
                    .getObjectRequest(get.build())
                    .build(),
            )
        }

        return PresignedUrl(
            url = presigned.url().toString(),
            headers = emptyMap(),
            expiresAt = OffsetDateTime.ofInstant(presigned.expiration(), SEOUL),
        )
    }

    /** 객체 크기와 형식을 확인한다. 없으면 null */
    fun head(key: String): StoredObject? {
        requireConfigured()

        return try {
            val response = client.headObject(HeadObjectRequest.builder().bucket(properties.bucket).key(key).build())
            StoredObject(contentLength = response.contentLength(), contentType = response.contentType())
        } catch (_: NoSuchKeyException) {
            null
        } catch (e: S3Exception) {
            if (e.statusCode() == 404) null else throw ServiceException(CampaignResult.STORAGE_ERROR, e)
        } catch (e: SdkException) {
            throw ServiceException(CampaignResult.STORAGE_ERROR, e)
        }
    }

    /** 객체 앞부분 등 일부 바이트를 읽는다(최대 1MB). 객체가 없으면 null, 시작 위치가 객체 끝을 넘으면 빈 배열 */
    fun readRange(
        key: String,
        offset: Long,
        length: Int,
    ): ByteArray? {
        requireConfigured()
        if (offset < 0 || length < 1 || length > MAX_RANGE_BYTES) throw ServiceException(CampaignResult.STORAGE_INVALID_RANGE)
        val request = GetObjectRequest.builder()
            .bucket(properties.bucket)
            .key(key)
            .range("bytes=$offset-${offset + length - 1}")
            .build()

        return try {
            client.getObjectAsBytes(request).asByteArray()
        } catch (_: NoSuchKeyException) {
            null
        } catch (e: S3Exception) {
            when (e.statusCode()) {
                404 -> null
                416 -> ByteArray(0)
                else -> throw ServiceException(CampaignResult.STORAGE_ERROR, e)
            }
        } catch (e: SdkException) {
            throw ServiceException(CampaignResult.STORAGE_ERROR, e)
        }
    }

    /** 트랜잭션이 커밋된 뒤 객체를 지운다. 롤백이면 지우지 않고, 삭제 실패는 로그만 남긴다. */
    fun deleteAfterCommit(keys: Collection<String>) {
        val targets = keys.filter { it.isNotBlank() }.distinct()
        if (targets.isEmpty()) return

        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(
                object : TransactionSynchronization {
                    override fun afterCommit() = deleteAsync(targets)
                },
            )
        } else {
            deleteNow(targets)
        }
    }

    private fun isUploadKey(key: String): Boolean =
        UPLOAD_KEY_PREFIXES.any { key.startsWith(it) && key.length > it.length } && ".." !in key && "//" !in key

    /** 실제로 쓰는 GET URL 만료 시간 */
    internal fun downloadExpiry(): Duration {
        val configured = properties.downloadExpiry.takeIf { it.isPositive } ?: MAX_DOWNLOAD_EXPIRY

        return minOf(configured, MAX_DOWNLOAD_EXPIRY)
    }

    private fun deleteAsync(keys: List<String>) {
        try {
            Thread.ofVirtual().name("campaign-storage-delete").start(MdcContextUtil.wrap { deleteNow(keys) })
        } catch (e: RuntimeException) {
            log.warn("[CampaignStorage] 객체 삭제 시작 실패: keys={}", keys, e)
        }
    }

    internal open fun deleteNow(keys: List<String>) {
        if (!properties.configured) return

        try {
            val response = client.deleteObjects(
                DeleteObjectsRequest.builder()
                    .bucket(properties.bucket)
                    .delete(Delete.builder().objects(keys.map { ObjectIdentifier.builder().key(it).build() }).build())
                    .build(),
            )
            response.errors().forEach {
                log.warn("[CampaignStorage] 객체 삭제 거절: key={}, code={}, message={}", it.key(), it.code(), it.message())
            }
        } catch (e: RuntimeException) {
            log.warn("[CampaignStorage] 객체 삭제 실패: keys={}", keys, e)
        }
    }

    private fun requireConfigured() {
        if (!properties.configured) throw ServiceException(CampaignResult.STORAGE_NOT_CONFIGURED)
    }

    private fun <T> storageCall(block: () -> T): T = try {
        block()
    } catch (e: SdkException) {
        throw ServiceException(CampaignResult.STORAGE_ERROR, e)
    }

    companion object {

        val MAX_DOWNLOAD_EXPIRY: Duration = Duration.ofMinutes(5)
        const val MAX_RANGE_BYTES: Int = 1024 * 1024
        val UPLOAD_KEY_PREFIXES: List<String> = listOf("creative/")
        private val SEOUL: ZoneId = ZoneId.of("Asia/Seoul")
    }
}

/** presigned 요청. `headers`는 브라우저가 같이 보내야 하는 서명 헤더 */
data class PresignedUrl(
    val url: String,
    val headers: Map<String, String>,
    val expiresAt: OffsetDateTime,
)

/** HEAD로 확인한 객체 정보 */
data class StoredObject(
    val contentLength: Long,
    val contentType: String?,
)
