package com.media.bus.app.security

import org.springframework.boot.context.properties.ConfigurationProperties

/** 로그인 세션 쿠키 설정 */
@ConfigurationProperties("cookie")
data class CookieProperties(
    val secure: Boolean = false,
)
