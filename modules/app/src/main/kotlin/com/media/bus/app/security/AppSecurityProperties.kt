package com.media.bus.app.security

import org.springframework.boot.context.properties.ConfigurationProperties

/** 보안 필터 체인 설정 */
@ConfigurationProperties("app.security")
data class AppSecurityProperties(
    val exposeApiDocs: Boolean = false,
)
