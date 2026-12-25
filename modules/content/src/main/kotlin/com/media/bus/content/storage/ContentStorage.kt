package com.media.bus.content.storage

import com.media.bus.common.storage.ObjectStorage
import com.media.bus.content.repository.ContentImageRepository
import com.media.bus.content.result.ContentResult
import org.springframework.boot.context.properties.EnableConfigurationProperties
import org.springframework.stereotype.Component
import java.time.OffsetDateTime

/** 브라우저 직접 업로드용 presigned URL 발급과 객체 확인·삭제 */
@Component
@EnableConfigurationProperties(ContentStorageProperties::class)
class ContentStorage(
    private val properties: ContentStorageProperties,
    private val contentImageRepository: ContentImageRepository,
) {

    private val objects = ObjectStorage(
        properties = properties,
        name = "ContentStorage",
        notConfigured = ContentResult.STORAGE_NOT_CONFIGURED,
        failed = ContentResult.STORAGE_ERROR,
    )

    val maxUploadBytes: Long
        get() = properties.maxUploadBytes

    /** 정해진 형식·크기로만 올릴 수 있는 PUT URL을 발급한다. */
    fun presignUpload(
        key: String,
        contentType: String,
        contentLength: Long,
    ): PresignedUpload {
        val presigned = objects.presignPut(key, contentType, contentLength, properties.uploadExpiry)

        return PresignedUpload(url = presigned.url, headers = presigned.headers, expiresAt = presigned.expiresAt)
    }

    /** 객체가 저장소에 있는지 확인한다. */
    fun exists(key: String): Boolean = objects.head(key) != null

    /** 공개 URL. 저장소 설정이 없으면 키를 그대로 돌려준다. */
    fun publicUrl(key: String): String =
        if (properties.publicBaseUrl.isBlank()) key else "${properties.publicBaseUrl.trimEnd('/')}/$key"

    /** 트랜잭션이 커밋된 뒤 어떤 글도 쓰지 않는 객체만 지운다. 롤백이면 지우지 않고, 확인이나 삭제 실패는 로그만 남긴다. */
    fun deleteAfterCommit(keys: Collection<String>) = objects.deleteAfterCommit(keys, contentImageRepository::findInUse)
}

/** presigned PUT 결과 */
data class PresignedUpload(
    val url: String,
    val headers: Map<String, String>,
    val expiresAt: OffsetDateTime,
)
