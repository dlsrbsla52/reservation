package com.media.bus.common.storage

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials
import software.amazon.awssdk.auth.credentials.AwsCredentials
import software.amazon.awssdk.auth.credentials.AwsSessionCredentials
import software.amazon.awssdk.auth.credentials.DefaultCredentialsProvider
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider
import software.amazon.awssdk.services.s3.model.GetObjectRequest
import software.amazon.awssdk.services.s3.presigner.model.GetObjectPresignRequest
import java.net.URI
import java.time.Duration
import java.time.Instant

/** 저장소 클라이언트의 자격 증명 선택과 설정 완료 판정 */
class ObjectStorageClientFactoryTest {

    private data class TestProperties(
        override val endpoint: String = "http://localhost:9000",
        override val presignEndpoint: String = "",
        override val region: String = "us-east-1",
        override val bucket: String = "test-bucket",
        override val accessKey: String = "",
        override val secretKey: String = "",
        override val pathStyle: Boolean = true,
        override val allowDefaultCredentials: Boolean = true,
        override val apiCallTimeout: Duration = Duration.ofSeconds(5),
        override val apiCallAttemptTimeout: Duration = Duration.ofSeconds(2),
    ) : ObjectStorageProperties

    @Test
    fun `키가 둘 다 비면 기본 자격 증명 체인을 쓴다`() {
        val properties = TestProperties()

        val provider = ObjectStorageClientFactory.credentialsProvider(properties)

        assertThat(provider).isInstanceOf(DefaultCredentialsProvider::class.java)
        assertThat(properties.usesDefaultCredentials).isTrue()
        assertThat(properties.configured).isTrue()
    }

    @Test
    fun `키가 있으면 그 키로 서명한다`() {
        val properties = TestProperties(accessKey = "test-access-key", secretKey = "test-secret-key")

        val provider = ObjectStorageClientFactory.credentialsProvider(properties)

        assertThat(provider).isInstanceOf(StaticCredentialsProvider::class.java)
        val credentials: AwsCredentials = provider.resolveCredentials()
        assertThat(credentials.accessKeyId()).isEqualTo("test-access-key")
        assertThat(credentials.secretAccessKey()).isEqualTo("test-secret-key")
    }

    @Test
    fun `키를 하나만 채우면 설정되지 않은 것으로 본다`() {
        assertThat(TestProperties(accessKey = "test-access-key").configured).isFalse()
        assertThat(TestProperties(secretKey = "test-secret-key").configured).isFalse()
    }

    @Test
    fun `기본 체인을 허용하지 않으면 키가 빈 설정은 설정되지 않은 것으로 본다`() {
        assertThat(TestProperties(allowDefaultCredentials = false).configured).isFalse()
        assertThat(TestProperties(allowDefaultCredentials = false, accessKey = "a", secretKey = "b").configured).isTrue()
    }

    @Test
    fun `정적 키는 서명 기간을 줄이지 않는다`() {
        val provider = StaticCredentialsProvider.create(AwsBasicCredentials.create("a", "b"))

        assertThat(ObjectStorageClientFactory.signatureDuration(provider, Duration.ofMinutes(10))).isEqualTo(Duration.ofMinutes(10))
    }

    @Test
    fun `임시 자격 증명은 만료 시각 앞까지만 서명한다`() {
        val now = Instant.parse("2026-01-01T00:00:00Z")
        val session = { expiresIn: Duration ->
            StaticCredentialsProvider.create(
                AwsSessionCredentials.builder().accessKeyId("a").secretAccessKey("b").sessionToken("t")
                    .expirationTime(now.plus(expiresIn)).build(),
            )
        }

        assertThat(ObjectStorageClientFactory.signatureDuration(session(Duration.ofMinutes(3)), Duration.ofMinutes(10), now))
            .isEqualTo(Duration.ofMinutes(3).minus(ObjectStorageClientFactory.SIGNATURE_EXPIRY_MARGIN))
        assertThat(ObjectStorageClientFactory.signatureDuration(session(Duration.ofHours(6)), Duration.ofMinutes(10), now))
            .isEqualTo(Duration.ofMinutes(10))
        assertThat(ObjectStorageClientFactory.signatureDuration(session(Duration.ofSeconds(5)), Duration.ofMinutes(10), now))
            .isEqualTo(Duration.ofSeconds(1))
    }

    @Test
    fun `주소나 버킷이 없으면 설정되지 않은 것으로 본다`() {
        assertThat(TestProperties(endpoint = "").configured).isFalse()
        assertThat(TestProperties(bucket = " ").configured).isFalse()
    }

    @Test
    fun `presigner는 브라우저 주소로 URL을 만든다`() {
        val properties = TestProperties(
            endpoint = "http://rustfs:9000",
            presignEndpoint = "http://localhost:9000",
            accessKey = "test-access-key",
            secretKey = "test-secret-key",
        )
        val credentials = ObjectStorageClientFactory.credentialsProvider(properties)

        val url = ObjectStorageClientFactory.createPresigner(properties, credentials).use { presigner ->
            presigner.presignGetObject(
                GetObjectPresignRequest.builder()
                    .signatureDuration(Duration.ofMinutes(1))
                    .getObjectRequest(GetObjectRequest.builder().bucket("test-bucket").key("a.txt").build())
                    .build(),
            ).url()
        }

        assertThat(URI.create(url.toString()).authority).isEqualTo("localhost:9000")
        assertThat(url.path).isEqualTo("/test-bucket/a.txt")
    }
}
