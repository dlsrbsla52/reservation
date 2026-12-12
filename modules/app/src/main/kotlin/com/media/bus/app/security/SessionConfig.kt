package com.media.bus.app.security

import com.media.bus.iam.auth.session.LoginSessionProperties
import org.springframework.boot.context.properties.EnableConfigurationProperties
import org.springframework.boot.web.servlet.FilterRegistrationBean
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.data.redis.serializer.JacksonJsonRedisSerializer
import org.springframework.data.redis.serializer.RedisSerializer
import org.springframework.session.web.http.HttpSessionIdResolver
import org.springframework.session.web.http.SessionRepositoryFilter

/** 로그인 세션의 쿠키·저장 형식·장애 응답 설정 */
@Configuration
@EnableConfigurationProperties(CookieProperties::class)
class SessionConfig {

    @Bean
    fun httpSessionIdResolver(
        cookieProperties: CookieProperties,
        properties: LoginSessionProperties,
    ): HttpSessionIdResolver = SiteSessionIdResolver(cookieProperties.secure, properties)

    /** 기본값인 Java 직렬화 대신 JSON으로 저장한다. Spring Session이 이 빈 이름을 찾으므로 바꾸지 않는다. */
    @Bean
    fun springSessionDefaultRedisSerializer(): RedisSerializer<Any> = JacksonJsonRedisSerializer(Any::class.java)

    /** 세션 저장은 Spring Session 필터가 끝날 때 일어나므로 그보다 바깥에 둔다. */
    @Bean
    fun sessionStoreFailureFilter(errorResponseWriter: ErrorResponseWriter): FilterRegistrationBean<SessionStoreFailureFilter> =
        FilterRegistrationBean(SessionStoreFailureFilter(errorResponseWriter)).apply {
            order = SessionRepositoryFilter.DEFAULT_ORDER - 1
        }
}
