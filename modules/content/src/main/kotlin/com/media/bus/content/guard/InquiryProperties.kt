package com.media.bus.content.guard

import jakarta.validation.constraints.Min
import org.hibernate.validator.constraints.time.DurationMin
import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.validation.annotation.Validated
import java.time.Duration

/** 공개 온라인 문의의 IP별 호출 한도(1회·1초 이상)와 처리 완료 후 보관 기간(1일 이상) 설정 */
@Validated
@ConfigurationProperties("content.inquiry")
data class InquiryProperties(
    @field:Min(1)
    val rateLimit: Int = 5,
    @field:DurationMin(seconds = 1)
    val rateWindow: Duration = Duration.ofMinutes(10),
    @field:DurationMin(days = 1)
    val retention: Duration = Duration.ofDays(90),
)
