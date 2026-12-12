package com.media.bus.stop.client

import org.springframework.boot.context.properties.ConfigurationProperties

/** 서울 열린데이터광장 공공 API 접속 설정 */
@ConfigurationProperties("seoul.api")
data class SeoulApiProperties(
    val key: String,
    val baseUrl: String = "http://openapi.seoul.go.kr:8088",
)
