package com.media.bus.stop.client

import org.springframework.boot.context.properties.ConfigurationProperties
import java.time.Duration

/** 서울 열린데이터광장 공공 API 접속 설정. readTimeout은 응답 본문을 끝까지 받는 시간까지 센다 */
@ConfigurationProperties("seoul.api")
data class SeoulApiProperties(
    val key: String,
    val baseUrl: String = "http://openapi.seoul.go.kr:8088",
    val connectTimeout: Duration = Duration.ofSeconds(5),
    val readTimeout: Duration = Duration.ofSeconds(30),
) {

    /** API 키를 가린다. */
    override fun toString(): String =
        "SeoulApiProperties(key=****, baseUrl=$baseUrl, connectTimeout=$connectTimeout, readTimeout=$readTimeout)"
}
