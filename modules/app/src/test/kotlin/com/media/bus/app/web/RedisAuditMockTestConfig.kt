package com.media.bus.app.web

import com.media.bus.iam.audit.service.AuditLogService
import io.mockk.mockk
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Primary
import org.springframework.data.redis.core.StringRedisTemplate

/** Redis와 감사 로그를 목으로 바꿔 DB만 실제로 쓰는 테스트 설정 */
@TestConfiguration
class RedisAuditMockTestConfig {

    @Bean
    @Primary
    fun mockRedisTemplate(): StringRedisTemplate = mockk(relaxed = true)

    @Bean
    @Primary
    fun mockAuditLogService(): AuditLogService = mockk(relaxed = true)
}
