package com.media.bus.campaign.storage

import com.media.bus.common.storage.ObjectStorageProperties
import org.springframework.boot.context.properties.ConfigurationProperties
import java.time.Duration

/** 보고서·소재 비공개 저장소(S3 호환: 운영 S3, 로컬 RustFS) 설정 */
@ConfigurationProperties("campaign.storage")
data class CampaignStorageProperties(
    override val endpoint: String = "",
    override val presignEndpoint: String = "",
    override val region: String = "ap-northeast-2",
    override val bucket: String = "",
    override val accessKey: String = "",
    override val secretKey: String = "",
    override val pathStyle: Boolean = false,
    override val allowDefaultCredentials: Boolean = true,
    val uploadExpiry: Duration = Duration.ofMinutes(10),
    val maxUploadBytes: Long = 32L * 1024 * 1024,
    val downloadExpiry: Duration = MAX_DOWNLOAD_EXPIRY,
    override val apiCallTimeout: Duration = Duration.ofSeconds(5),
    override val apiCallAttemptTimeout: Duration = Duration.ofSeconds(2),
) : ObjectStorageProperties {

    /** 실제로 쓰는 GET URL 만료 시간. 설정이 0 이하이거나 5분을 넘으면 5분이다 */
    fun effectiveDownloadExpiry(): Duration =
        if (downloadExpiry.isPositive) minOf(downloadExpiry, MAX_DOWNLOAD_EXPIRY) else MAX_DOWNLOAD_EXPIRY

    companion object {

        val MAX_DOWNLOAD_EXPIRY: Duration = Duration.ofMinutes(5)
    }
}
