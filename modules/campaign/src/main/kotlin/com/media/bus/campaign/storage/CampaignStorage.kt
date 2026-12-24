package com.media.bus.campaign.storage

import com.media.bus.campaign.result.CampaignResult
import com.media.bus.common.exceptions.BusinessException
import com.media.bus.common.exceptions.ServiceException
import com.media.bus.common.storage.ObjectStorage
import org.slf4j.LoggerFactory
import org.springframework.boot.context.properties.EnableConfigurationProperties
import org.springframework.http.ContentDisposition
import org.springframework.stereotype.Component
import java.nio.charset.StandardCharsets
import java.time.Duration
import java.time.OffsetDateTime

/** 보고서·소재 비공개 버킷 접근. 공개 URL은 만들지 않고 짧은 presigned URL로만 내보낸다 */
@Component
@EnableConfigurationProperties(CampaignStorageProperties::class)
class CampaignStorage(
    private val properties: CampaignStorageProperties,
) {

    private val log = LoggerFactory.getLogger(CampaignStorage::class.java)

    private val objects = ObjectStorage(
        properties = properties,
        name = "CampaignStorage",
        notConfigured = CampaignResult.STORAGE_NOT_CONFIGURED,
        failed = CampaignResult.STORAGE_ERROR,
    )

    /** 정해진 형식·크기로만 올릴 수 있는 PUT URL을 발급한다. 키는 업로드 접두사 아래만, 크기는 1바이트~`max-upload-bytes`만 받는다. */
    fun presignUpload(
        key: String,
        contentType: String,
        contentLength: Long,
    ): PresignedUrl {
        objects.requireConfigured()

        if (!isUploadKey(key)) {
            log.warn("[CampaignStorage] 업로드 접두사 밖 키: key={}", key)
            throw ServiceException(CampaignResult.STORAGE_INVALID_KEY)
        }

        if (contentLength !in 1..properties.maxUploadBytes) throw BusinessException(CampaignResult.UPLOAD_SIZE_OUT_OF_RANGE)
        val presigned = objects.presignPut(key, contentType, contentLength, properties.uploadExpiry)

        return PresignedUrl(url = presigned.url, headers = presigned.headers, expiresAt = presigned.expiresAt)
    }

    /** 내려받기·보기용 GET URL을 발급한다. 만료는 설정과 상관없이 5분을 넘지 않는다. 파일 이름을 주면 첨부로 내려받게 한다. */
    fun presignDownload(key: String, downloadFileName: String?): PresignedUrl {
        objects.requireConfigured()
        val disposition = downloadFileName?.let {
            ContentDisposition.attachment().filename(it, StandardCharsets.UTF_8).build().toString()
        }
        val presigned = objects.presignGet(key, disposition, downloadExpiry())

        return PresignedUrl(url = presigned.url, headers = presigned.headers, expiresAt = presigned.expiresAt)
    }

    /** 객체 크기와 형식을 확인한다. 없으면 null */
    fun head(key: String): StoredObject? =
        objects.head(key)?.let { StoredObject(contentLength = it.contentLength(), contentType = it.contentType()) }

    /** 객체 앞부분 등 일부 바이트를 읽는다(최대 1MB). 객체가 없으면 null, 시작 위치가 객체 끝을 넘으면 빈 배열 */
    fun readRange(
        key: String,
        offset: Long,
        length: Int,
    ): ByteArray? {
        objects.requireConfigured()
        if (offset < 0 || length < 1 || length > MAX_RANGE_BYTES) throw ServiceException(CampaignResult.STORAGE_INVALID_RANGE)

        return objects.readRange(key, offset, length)
    }

    /** 트랜잭션이 커밋된 뒤 객체를 지운다. 롤백이면 지우지 않고, 삭제 실패는 로그만 남긴다. */
    fun deleteAfterCommit(keys: Collection<String>) = objects.deleteAfterCommit(keys)

    private fun isUploadKey(key: String): Boolean =
        UPLOAD_KEY_PREFIXES.any { key.startsWith(it) && key.length > it.length } && ".." !in key && "//" !in key

    /** 실제로 쓰는 GET URL 만료 시간 */
    internal fun downloadExpiry(): Duration {
        val configured = properties.downloadExpiry.takeIf { it.isPositive } ?: MAX_DOWNLOAD_EXPIRY

        return minOf(configured, MAX_DOWNLOAD_EXPIRY)
    }

    companion object {

        val MAX_DOWNLOAD_EXPIRY: Duration = Duration.ofMinutes(5)
        const val MAX_RANGE_BYTES: Int = 1024 * 1024
        val UPLOAD_KEY_PREFIXES: List<String> = listOf("creative/")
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
