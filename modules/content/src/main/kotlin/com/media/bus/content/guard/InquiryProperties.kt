package com.media.bus.content.guard

import org.springframework.boot.context.properties.ConfigurationProperties
import java.time.Duration

/** 공개 온라인 문의의 IP별 호출 한도와 처리 완료 후 보관 기간 설정 */
@ConfigurationProperties("content.inquiry")
data class InquiryProperties(
    val rateLimit: Int = 5,
    val rateWindow: Duration = Duration.ofMinutes(10),
    val retention: Duration = Duration.ofDays(90),
)
