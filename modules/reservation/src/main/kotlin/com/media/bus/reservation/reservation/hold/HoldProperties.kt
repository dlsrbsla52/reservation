package com.media.bus.reservation.reservation.hold

import jakarta.validation.constraints.Positive
import org.hibernate.validator.constraints.time.DurationMin
import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.validation.annotation.Validated
import java.time.Duration

/** 선점(hold) 정책 설정. 기간(1분 이상)·Redis 유지 시간(1초 이상)·만료 처리 묶음(1건 이상)이 어긋나면 앱이 시작하지 않는다. */
@Validated
@ConfigurationProperties(prefix = "reservation.hold")
data class HoldProperties(
    @field:DurationMin(minutes = 1)
    val duration: Duration = Duration.ofDays(7),
    val maxActivePerMember: Int = 100,
    @field:DurationMin(seconds = 1)
    val gateTtl: Duration = Duration.ofSeconds(5),
    @field:DurationMin(seconds = 1)
    val occupiedCacheTtl: Duration = Duration.ofSeconds(30),
    @field:Positive
    val expiryBatchSize: Int = 100,
    val maxActivePerAgency: Int = 200,
)
