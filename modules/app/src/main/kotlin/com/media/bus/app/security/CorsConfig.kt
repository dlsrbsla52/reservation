package com.media.bus.app.security

import org.springframework.boot.context.properties.EnableConfigurationProperties
import org.springframework.boot.web.servlet.FilterRegistrationBean
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.web.cors.CorsConfiguration
import org.springframework.web.cors.CorsConfigurationSource
import org.springframework.web.cors.UrlBasedCorsConfigurationSource
import org.springframework.web.filter.CorsFilter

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
            ApiPathPolicy.ADMIN_SITE_PREFIXES.forEach { registerCorsConfiguration("$it/**", adminOnly) }
            registerCorsConfiguration("/**", common)
        }
    }

    /** 본문 제한 필터가 끝낸 413도 브라우저가 읽을 수 있게 그 바로 앞에서 CORS 헤더를 붙인다. `CorsFilter`를 빈으로 내놓으면 Spring Security가 가져다 쓴다. */
    @Bean
    fun corsFilterRegistration(corsConfigurationSource: CorsConfigurationSource): FilterRegistrationBean<CorsFilter> =
        FilterRegistrationBean(CorsFilter(corsConfigurationSource)).apply {
            order = RequestBodyLimitFilter.ORDER - 1
        }

    private fun corsConfiguration(origins: List<String>) = CorsConfiguration().apply {
        allowedOrigins = origins
        allowedMethods = listOf("GET", "POST", "PUT", "DELETE", "OPTIONS")
        allowedHeaders = listOf("*")
        allowCredentials = true
        maxAge = 3600L
    }
}
