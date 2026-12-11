package com.media.bus.iam.auth.session

import org.springframework.boot.context.properties.EnableConfigurationProperties
import org.springframework.context.annotation.Configuration

/** 로그인 세션 설정 바인딩 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(LoginSessionProperties::class)
class LoginSessionConfig
