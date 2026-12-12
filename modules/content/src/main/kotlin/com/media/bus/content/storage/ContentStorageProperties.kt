package com.media.bus.content.storage

import com.media.bus.common.storage.ObjectStorageProperties
import org.springframework.boot.context.properties.ConfigurationProperties
import java.time.Duration

/** 이미지 저장소(S3 호환: 운영 S3, 로컬 RustFS) 설정 */
@ConfigurationProperties("content.storage")
data class ContentStorageProperties(
    override val endpoint: String = "",
    override val presignEndpoint: String = "",
    override val region: String = "ap-northeast-2",
    override val bucket: String = "",
    override val accessKey: String = "",
    override val secretKey: String = "",
    val publicBaseUrl: String = "",
    override val pathStyle: Boolean = false,
    override val allowDefaultCredentials: Boolean = true,
    val uploadExpiry: Duration = Duration.ofMinutes(10),
    val maxUploadBytes: Long = 10L * 1024 * 1024,
    override val apiCallTimeout: Duration = Duration.ofSeconds(5),
    override val apiCallAttemptTimeout: Duration = Duration.ofSeconds(2),
) : ObjectStorageProperties {

    override val configured: Boolean
        get() = super.configured && publicBaseUrl.isNotBlank()
}
