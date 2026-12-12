package com.media.bus.app.security

import com.media.bus.iam.auth.session.LoginSessionService
import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.boot.context.properties.EnableConfigurationProperties
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.core.env.Environment
import org.springframework.security.config.annotation.web.builders.HttpSecurity
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity
import org.springframework.security.config.http.SessionCreationPolicy
import org.springframework.security.web.SecurityFilterChain
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter
import org.springframework.web.cors.CorsConfigurationSource
import org.springframework.web.servlet.HandlerExceptionResolver

/** 단일 보안 필터 체인. 로그인 세션은 [SessionAuthenticationFilter]가 다루므로 Spring Security의 세션 기능은 쓰지 않는다. */
@Configuration
@EnableWebSecurity
@EnableConfigurationProperties(AppSecurityProperties::class)
class SecurityConfig {

    @Bean
    fun securityFilterChain(
        http: HttpSecurity,
        loginSessionService: LoginSessionService,
        errorResponseWriter: ErrorResponseWriter,
        @Qualifier("handlerExceptionResolver") exceptionResolver: HandlerExceptionResolver,
        corsConfigurationSource: CorsConfigurationSource,
        securityProperties: AppSecurityProperties,
        environment: Environment,
    ): SecurityFilterChain {
        val configuredManagementPort = environment.getProperty("management.server.port", Int::class.java)
        val managementPort: () -> Int? = {
            if (configuredManagementPort == 0) environment.getProperty("local.management.port", Int::class.java)
            else configuredManagementPort
        }

        return http
            .csrf { it.disable() }
            .cors { it.configurationSource(corsConfigurationSource) }
            .sessionManagement { it.sessionCreationPolicy(SessionCreationPolicy.STATELESS) }
            .httpBasic { it.disable() }
            .formLogin { it.disable() }
            .logout { it.disable() }
            .addFilterBefore(
                SessionAuthenticationFilter(
                    loginSessionService,
                    errorResponseWriter,
                    exceptionResolver,
                    securityProperties.exposeApiDocs,
                    managementPort,
                ),
                UsernamePasswordAuthenticationFilter::class.java,
            )
            .authorizeHttpRequests { it.anyRequest().permitAll() }
            .build()
    }
}
