package com.media.bus.common.storage

import com.media.bus.common.exceptions.ServiceException
import com.media.bus.common.logging.MdcContextUtil
import com.media.bus.common.result.Result
import com.media.bus.common.time.SEOUL_ZONE
import io.github.resilience4j.bulkhead.BulkheadFullException
import org.slf4j.LoggerFactory
import org.springframework.transaction.support.TransactionSynchronization
import org.springframework.transaction.support.TransactionSynchronizationManager
import software.amazon.awssdk.core.exception.SdkException
import software.amazon.awssdk.services.s3.S3Client
import software.amazon.awssdk.services.s3.model.Delete
import software.amazon.awssdk.services.s3.model.DeleteObjectsRequest
import software.amazon.awssdk.services.s3.model.GetObjectRequest
import software.amazon.awssdk.services.s3.model.HeadObjectRequest
import software.amazon.awssdk.services.s3.model.HeadObjectResponse
import software.amazon.awssdk.services.s3.model.NoSuchKeyException
import software.amazon.awssdk.services.s3.model.ObjectIdentifier
import software.amazon.awssdk.services.s3.model.PutObjectRequest
import software.amazon.awssdk.services.s3.model.S3Exception
import software.amazon.awssdk.services.s3.presigner.S3Presigner
import software.amazon.awssdk.services.s3.presigner.model.GetObjectPresignRequest
import software.amazon.awssdk.services.s3.presigner.model.PutObjectPresignRequest
import java.time.Duration
import java.time.Instant
import java.time.OffsetDateTime

/**
 * ## S3 호환 저장소 버킷 하나에 대한 호출
 *
 * 빈이 아니다. 모듈의 저장소 클래스(`ContentStorage`, `CampaignStorage`)가 `private` 필드로 갖고,
 * 키 접두사·크기·만료 상한·공개 주소 같은 정책은 모듈이 이 클래스를 부르기 전에 검사한다.
 *
 * - 클라이언트와 presigner는 처음 쓸 때 만든다. 설정이 비어 있어도 앱은 기동한다.
 * - 설정이 없으면 [notConfigured], 저장소 호출이 실패하면 [failed]를 담은 [ServiceException]을 던진다(원인 유지).
 * - 삭제는 예외를 내보내지 않고 로그만 남긴다.
 *
 * @param name 로그와 삭제 스레드 이름에 쓰는 저장소 이름
 */
class ObjectStorage(
    private val properties: ObjectStorageProperties,
    private val name: String,
    private val notConfigured: Result,
    private val failed: Result,
) {

    private val log = LoggerFactory.getLogger(ObjectStorage::class.java)

    private val credentials by lazy { ObjectStorageClientFactory.credentialsProvider(properties) }

    private val client: S3Client by lazy { ObjectStorageClientFactory.createClient(properties, credentials) }

    private val presigner: S3Presigner by lazy { ObjectStorageClientFactory.createPresigner(properties, credentials) }

    /** 저장소 설정이 없으면 거절한다. 모듈이 자기 검사보다 설정 확인을 먼저 할 때도 쓴다. */
    fun requireConfigured() {
        if (!properties.configured) throw ServiceException(notConfigured)
    }

    /**
     * 정해진 형식·크기로만 올릴 수 있는 PUT URL을 발급한다. 저장소를 부르지 않는다.
     *
     * [onlyIfAbsent]가 `true`면 `If-None-Match: *`를 서명에 넣는다. 같은 키의 객체가 이미 있으면 저장소가 412로 거절한다.
     * 브라우저는 돌려준 `headers`를 모두 보내야 하고, 버킷 CORS가 그 헤더를 허용해야 한다.
     */
    fun presignPut(
        key: String,
        contentType: String,
        contentLength: Long,
        expiry: Duration,
        onlyIfAbsent: Boolean = false,
    ): PresignedObjectUrl {
        requireConfigured()
        val put = PutObjectRequest.builder()
            .bucket(properties.bucket)
            .key(key)
            .contentType(contentType)
            .contentLength(contentLength)
        if (onlyIfAbsent) put.ifNoneMatch(ANY_OBJECT)
        val presigned = storageCall {
            presigner.presignPutObject(
                PutObjectPresignRequest.builder()
                    .signatureDuration(ObjectStorageClientFactory.signatureDuration(credentials, expiry))
                    .putObjectRequest(put.build())
                    .build(),
            )
        }
        val conditionHeaders: Map<String, String> = if (onlyIfAbsent) mapOf("If-None-Match" to ANY_OBJECT) else emptyMap()

        return PresignedObjectUrl(
            url = presigned.url().toString(),
            headers = mapOf("Content-Type" to contentType) + conditionHeaders,
            expiresAt = seoulTime(presigned.expiration()),
        )
    }

    /** 내려받기 GET URL을 발급한다. [contentDisposition]을 주면 저장소가 그 헤더로 응답한다. */
    fun presignGet(
        key: String,
        contentDisposition: String?,
        expiry: Duration,
    ): PresignedObjectUrl {
        requireConfigured()
        val get = GetObjectRequest.builder().bucket(properties.bucket).key(key)
        if (contentDisposition != null) get.responseContentDisposition(contentDisposition)
        val presigned = storageCall {
            presigner.presignGetObject(
                GetObjectPresignRequest.builder()
                    .signatureDuration(ObjectStorageClientFactory.signatureDuration(credentials, expiry))
                    .getObjectRequest(get.build())
                    .build(),
            )
        }

        return PresignedObjectUrl(
            url = presigned.url().toString(),
            headers = emptyMap(),
            expiresAt = seoulTime(presigned.expiration()),
        )
    }

    /**
     * 객체 정보를 읽는다. 없으면(404) null
     *
     * HEAD 응답에는 본문이 없어 오류 코드를 알 수 없다. 버킷 이름이 틀려도 404라 객체가 없는 것과 구분하지 못하고 null을 돌려준다.
     */
    fun head(key: String): HeadObjectResponse? {
        requireConfigured()

        return storageCall {
            try {
                client.headObject(HeadObjectRequest.builder().bucket(properties.bucket).key(key).build())
            } catch (_: NoSuchKeyException) {
                null
            } catch (e: S3Exception) {
                if (e.statusCode() == NOT_FOUND) null else throw e
            }
        }
    }

    /**
     * [offset]부터 최대 [length]바이트를 읽는다. 객체가 없으면 null, 시작 위치가 객체 끝을 넘으면(416) 빈 배열
     *
     * 404라도 오류 코드가 `NoSuchBucket`이면 설정 잘못이므로 [failed]로 바꾼다. 본문 없는 404는 객체가 없는 것으로 본다.
     */
    fun readRange(
        key: String,
        offset: Long,
        length: Int,
    ): ByteArray? {
        requireConfigured()
        val request = GetObjectRequest.builder()
            .bucket(properties.bucket)
            .key(key)
            .range("bytes=$offset-${offset + length - 1}")
            .build()

        return storageCall {
            try {
                client.getObjectAsBytes(request).asByteArray()
            } catch (e: S3Exception) {
                when (e.statusCode()) {
                    NOT_FOUND -> if (e.awsErrorDetails()?.errorCode() == NO_SUCH_BUCKET) throw e else null
                    RANGE_NOT_SATISFIABLE -> ByteArray(0)
                    else -> throw e
                }
            }
        }
    }

    /**
     * 트랜잭션이 커밋된 뒤 객체를 지운다. 롤백이면 지우지 않고, 삭제 실패는 로그만 남긴다.
     *
     * 커밋 뒤 콜백은 아직 DB 연결을 쥐고 있으므로 가상 스레드로 넘긴다. 트랜잭션 밖에서 부르면 그 자리에서 지운다.
     * 키가 많으면 1,000개씩 나눠 보내고, 한 묶음이 실패해도 나머지를 보낸다. 저장소 설정이 없으면 지우지 않고 경고만 남긴다.
     *
     * **다른 `afterCommit` 콜백 안에서 부르지 않는다.** 그때 등록한 콜백은 실행되지 않아 객체가 지워지지 않는다.
     *
     * [findInUse]는 커밋 뒤 콜백 안이 아니라 콜백이 시작한 새 가상 스레드에서 부른다. 그 스레드는 바깥 트랜잭션의 연결과
     * 벌크헤드 퍼밋을 물려받지 않고, 바깥 트랜잭션도 그 스레드를 기다리지 않는다. 그래서 연결이 겹치지 않고, 확인이 DB를 읽으면
     * 자리를 따로 하나 얻는다. 자리가 없으면 확인 실패로 본다.
     *
     * @param keys 지울 객체 키. 빈 값과 중복은 뺀다
     * @param findInUse 묶음마다 삭제 요청 직전에 받은 키 가운데 아직 쓰이는 키를 돌려주는 함수. 돌려준 키는 지우지 않는다.
     * 예외를 던지면 그 묶음을 하나도 지우지 않고 경고를 남긴 뒤 다음 묶음으로 간다. 주지 않으면 모두 지운다
     */
    fun deleteAfterCommit(keys: Collection<String>, findInUse: (List<String>) -> Set<String> = { emptySet() }) {
        val targets = keys.filter { it.isNotBlank() }.distinct()
        if (targets.isEmpty()) return

        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(
                object : TransactionSynchronization {
                    override fun afterCommit() = deleteAsync(targets, findInUse)
                },
            )
        } else {
            deleteNow(targets, findInUse)
        }
    }

    private fun deleteAsync(keys: List<String>, findInUse: (List<String>) -> Set<String>) {
        try {
            Thread.ofVirtual().name("$name-delete").start(MdcContextUtil.wrap { deleteNow(keys, findInUse) })
        } catch (e: RuntimeException) {
            log.warn("[{}] 객체 삭제 시작 실패: keys={}", name, keys, e)
        }
    }

    private fun deleteNow(keys: List<String>, findInUse: (List<String>) -> Set<String>) {
        if (!properties.configured) {
            log.warn("[{}] 저장소 설정이 없어 객체를 지우지 않음: count={}", name, keys.size)

            return
        }

        keys.chunked(MAX_DELETE_KEYS).forEach { batch ->
            val unused = unusedKeys(batch, findInUse)
            if (unused.isNotEmpty()) deleteBatch(unused)
        }
    }

    /**
     * 묶음에서 쓰이는 키를 뺀다. 확인에 실패하면 지울 키가 없는 것으로 본다.
     *
     * Exposed의 SQL 예외는 `RuntimeException`이 아니므로 `Exception`을 잡아야 다음 묶음으로 넘어간다.
     */
    private fun unusedKeys(keys: List<String>, findInUse: (List<String>) -> Set<String>): List<String> {
        val inUse = try {
            findInUse(keys)
        } catch (e: BulkheadFullException) {
            log.warn("[{}] DB 자리가 없어 사용 여부를 확인하지 못해 객체를 지우지 않음: keys={}, cause={}", name, keys, e.message)

            return emptyList()
        } catch (e: Exception) {
            log.warn("[{}] 사용 여부 확인에 실패해 객체를 지우지 않음: keys={}", name, keys, e)

            return emptyList()
        }
        val (kept, unused) = keys.partition { it in inUse }
        if (kept.isNotEmpty()) log.info("[{}] 쓰이고 있어 객체를 지우지 않음: keys={}", name, kept)

        return unused
    }

    private fun deleteBatch(keys: List<String>) {
        try {
            val response = client.deleteObjects(
                DeleteObjectsRequest.builder()
                    .bucket(properties.bucket)
                    .delete(Delete.builder().objects(keys.map { ObjectIdentifier.builder().key(it).build() }).build())
                    .build(),
            )
            response.errors().forEach {
                log.warn("[{}] 객체 삭제 거절: key={}, code={}, message={}", name, it.key(), it.code(), it.message())
            }
        } catch (e: RuntimeException) {
            log.warn("[{}] 객체 삭제 실패: keys={}", name, keys, e)
        }
    }

    private fun <T> storageCall(block: () -> T): T = try {
        block()
    } catch (e: SdkException) {
        throw ServiceException(failed, e)
    }

    private fun seoulTime(instant: Instant): OffsetDateTime = OffsetDateTime.ofInstant(instant, SEOUL_ZONE)

    private companion object {

        const val NOT_FOUND = 404
        const val RANGE_NOT_SATISFIABLE = 416
        const val NO_SUCH_BUCKET = "NoSuchBucket"
        const val ANY_OBJECT = "*"

        /** `DeleteObjects` 요청 하나에 담을 수 있는 키 수 */
        const val MAX_DELETE_KEYS = 1000
    }
}

/** presigned 요청. [headers]는 브라우저가 같이 보내야 하는 서명 헤더, [expiresAt]은 서울 시각이다. */
data class PresignedObjectUrl(
    val url: String,
    val headers: Map<String, String>,
    val expiresAt: OffsetDateTime,
)
