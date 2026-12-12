package com.media.bus.app.web

import com.media.bus.iam.audit.service.AuditLogService
import io.mockk.every
import io.mockk.mockk
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Primary
import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.data.redis.core.ValueOperations
import org.springframework.data.redis.core.script.RedisScript

/** Redis와 감사 로그를 목으로 바꿔 DB만 실제로 쓰는 테스트 설정 */
@TestConfiguration
class RedisAuditMockTestConfig {

    @Bean
    @Primary
    fun mockRedisTemplate(): StringRedisTemplate = mockk<StringRedisTemplate>(relaxUnitFun = true).also { it.answerAsEmptyRedis() }

    @Bean
    @Primary
    fun mockAuditLogService(): AuditLogService = mockk(relaxUnitFun = true)
}

/** 빈 Redis처럼 답하게 스텁한다(값 없음, 저장·삭제 성공, 호출 한도 통과). 테스트가 clearMocks로 지운 뒤에는 다시 부른다. */
fun StringRedisTemplate.answerAsEmptyRedis() {
    val emptyValues = mockk<ValueOperations<String, String>>(relaxUnitFun = true)
    every { emptyValues.get(any()) } returns null
    every { opsForValue() } returns emptyValues
    every { execute(any<RedisScript<Long>>(), any<List<String>>(), *anyVararg()) } returns 1L
    every { delete(any<String>()) } returns true
}
