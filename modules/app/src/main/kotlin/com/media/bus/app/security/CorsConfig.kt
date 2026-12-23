package com.media.bus.app.security

import org.springframework.boot.context.properties.EnableConfigurationProperties
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.web.cors.CorsConfiguration
import org.springframework.web.cors.CorsConfigurationSource
import org.springframework.web.cors.UrlBasedCorsConfigurationSource

/** CORS 설정 (예전 gateway `CorsConfig`의 서블릿판) */
@Configuration
@EnableConfigurationProperties(CorsProperties::class)
class CorsConfig(
    private val properties: CorsProperties,
) {

    @Bean
    fun corsConfigurationSource(): CorsConfigurationSource {
        val adminOrigin = properties.adminAllowedOrigin.ifBlank { properties.allowedOrigin }
        val adminOnly = corsConfiguration(listOf(adminOrigin))
        val common = corsConfiguration(listOf(properties.allowedOrigin, adminOrigin).distinct())

        return UrlBasedCorsConfigurationSource().apply {
            ADMIN_ONLY_PATTERNS.forEach { registerCorsConfiguration(it, adminOnly) }
            registerCorsConfiguration("/**", common)
        }
    }

    private fun corsConfiguration(origins: List<String>) = CorsConfiguration().apply {
        allowedOrigins = origins
        allowedMethods = listOf("GET", "POST", "PUT", "DELETE", "OPTIONS")
        allowedHeaders = listOf("*")
        allowCredentials = true
        maxAge = 3600L
    }

    companion object {

        val ADMIN_ONLY_PATTERNS = listOf("/api/v1/admin/**", "/api/v1/auth/admin/**", "/api/v1/partner/**")
    }
}
