package com.media.bus.app.security

import org.springframework.boot.context.properties.ConfigurationProperties

/** CORS 허용 origin 설정. 관리자 origin을 비우면 일반 origin과 같게 동작한다. */
@ConfigurationProperties("cors")
data class CorsProperties(
    val allowedOrigin: String,
    val adminAllowedOrigin: String = "",
)
