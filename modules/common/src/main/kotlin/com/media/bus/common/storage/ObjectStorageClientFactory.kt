package com.media.bus.common.storage

import software.amazon.awssdk.auth.credentials.AwsBasicCredentials
import software.amazon.awssdk.auth.credentials.AwsCredentialsProvider
import software.amazon.awssdk.auth.credentials.DefaultCredentialsProvider
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider
import software.amazon.awssdk.core.checksums.RequestChecksumCalculation
import software.amazon.awssdk.core.checksums.ResponseChecksumValidation
import software.amazon.awssdk.regions.Region
import software.amazon.awssdk.services.s3.S3Client
import software.amazon.awssdk.services.s3.S3Configuration
import software.amazon.awssdk.services.s3.presigner.S3Presigner
import java.net.URI
import java.time.Duration
import java.time.Instant
import kotlin.jvm.optionals.getOrNull

/**
 * ## S3 호환 저장소 클라이언트 생성
 *
 * `content`(공개 이미지 버킷)와 `campaign`(비공개 보고서·소재 버킷)이 같은 방식으로 클라이언트를 만들게 한다.
 * 빈이 아니라 함수 모음이다. 각 저장소 클래스가 처음 쓸 때(`lazy`) 불러, 설정이 비어 있어도 앱이 기동한다.
 *
 * - 자격 증명: 키가 둘 다 비면 [DefaultCredentialsProvider](EC2·ECS 역할), 있으면 정적 키.
 *   기본 체인은 임시 자격 증명을 캐시하고 갱신하므로 저장소 하나에 한 번만 만들어 클라이언트와 presigner가 함께 쓴다.
 * - 체크섬: `WHEN_REQUIRED`. SDK 2.30부터 기본값이 모든 요청에 CRC 체크섬을 붙이는데, R2·RustFS 같은 S3 호환 저장소가
 *   이를 거절하거나 presigned PUT 서명이 브라우저 요청과 어긋난다.
 * - 타임아웃: 호출 1건·시도 1회 상한을 설정에서 받는다. 저장소가 느려도 요청 스레드를 오래 붙잡지 않는다.
 * - 서명 기간: presigned URL은 서명에 쓴 자격 증명이 만료되면 같이 무효가 된다. 역할의 임시 자격 증명은 SDK가 만료 전에
 *   갱신하지만, 남은 수명보다 긴 URL을 서명하는 구간이 생긴다. [signatureDuration]으로 기간을 자격 증명 만료 앞까지 줄여
 *   응답의 만료 시각(`expiresAt`)이 실제와 어긋나지 않게 한다.
 */
object ObjectStorageClientFactory {

    /** 설정에 맞는 자격 증명 공급자. 키가 둘 다 비면 기본 체인이다. */
    fun credentialsProvider(properties: ObjectStorageProperties): AwsCredentialsProvider =
        if (properties.usesDefaultCredentials) {
            DefaultCredentialsProvider.builder().build()
        } else {
            StaticCredentialsProvider.create(AwsBasicCredentials.create(properties.accessKey, properties.secretKey))
        }

    /** 자격 증명 만료와 시계 차이를 감안해 서명 기간에서 빼는 여유 */
    val SIGNATURE_EXPIRY_MARGIN: Duration = Duration.ofSeconds(30)

    private val MIN_SIGNATURE_DURATION: Duration = Duration.ofSeconds(1)

    /** SigV4 presigned URL이 허용하는 가장 긴 기간 */
    private val MAX_SIGNATURE_DURATION: Duration = Duration.ofDays(7)

    /**
     * presigned URL 서명 기간. 항상 1초~7일 안의 값이다.
     *
     * `requested`가 1초보다 짧으면(0·음수 포함) 1초, 7일보다 길면 7일로 맞춘다. 정적 키처럼 만료가 없는 자격 증명이면 이 값을 쓴다.
     * 역할의 임시 자격 증명이면 `만료 시각 - now - 여유`보다 길지 않게 더 줄인다(최소 1초).
     * SDK가 돌려주는 `Optional` 만료 시각은 여기서 nullable로 바꾼다.
     */
    fun signatureDuration(
        credentials: AwsCredentialsProvider,
        requested: Duration,
        now: Instant = Instant.now(),
    ): Duration {
        val allowed = requested.coerceIn(MIN_SIGNATURE_DURATION, MAX_SIGNATURE_DURATION)
        val expiresAt = credentials.resolveCredentials().expirationTime().getOrNull() ?: return allowed
        val remaining = Duration.between(now, expiresAt).minus(SIGNATURE_EXPIRY_MARGIN)

        return remaining.coerceIn(MIN_SIGNATURE_DURATION, allowed)
    }

    /** 서버가 직접 호출(HEAD·GET·DELETE)할 때 쓰는 클라이언트 */
    fun createClient(properties: ObjectStorageProperties, credentials: AwsCredentialsProvider): S3Client =
        S3Client.builder()
            .region(Region.of(properties.region))
            .endpointOverride(URI.create(properties.endpoint))
            .credentialsProvider(credentials)
            .forcePathStyle(properties.pathStyle)
            .requestChecksumCalculation(RequestChecksumCalculation.WHEN_REQUIRED)
            .responseChecksumValidation(ResponseChecksumValidation.WHEN_REQUIRED)
            .overrideConfiguration {
                it.apiCallTimeout(properties.apiCallTimeout).apiCallAttemptTimeout(properties.apiCallAttemptTimeout)
            }
            .build()

    /** 브라우저에 줄 presigned URL을 만드는 presigner. 주소는 [ObjectStorageProperties.browserEndpoint]다. */
    fun createPresigner(properties: ObjectStorageProperties, credentials: AwsCredentialsProvider): S3Presigner =
        S3Presigner.builder()
            .region(Region.of(properties.region))
            .endpointOverride(URI.create(properties.browserEndpoint))
            .credentialsProvider(credentials)
            .serviceConfiguration(S3Configuration.builder().pathStyleAccessEnabled(properties.pathStyle).build())
            .build()
}
