package com.media.bus.app.security

import jakarta.validation.constraints.NotBlank
import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.validation.annotation.Validated

/** CORS 허용 origin 설정. 일반 origin은 비울 수 없고, 관리자 origin을 비우면 일반 origin과 같게 동작한다. */
@Validated
@ConfigurationProperties("cors")
data class CorsProperties(
    @field:NotBlank
    val allowedOrigin: String,
    val adminAllowedOrigin: String = "",
)
