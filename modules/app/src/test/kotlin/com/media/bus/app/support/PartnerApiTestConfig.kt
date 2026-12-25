package com.media.bus.app.support

import com.media.bus.app.web.answerAsEmptyRedis
import io.mockk.mockk
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Import
import org.springframework.context.annotation.Primary
import org.springframework.core.env.Environment
import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.security.crypto.password.PasswordEncoder
import org.springframework.session.FindByIndexNameSessionRepository
import org.springframework.session.MapSession
import org.springframework.transaction.PlatformTransactionManager
import tools.jackson.databind.json.JsonMapper

/** Redis만 빈 저장소처럼 답하게 바꾸고 DB와 감사 로그는 실제로 쓰는 파트너 계정 테스트 설정. 켜지 않으면 그대로 통과시키는 훅 셋을 함께 넣어 컨텍스트 하나를 같이 쓴다 */
@TestConfiguration
@Import(PartnerPortCreateHook::class, PartnerBookingAdminPortHook::class, SqlRecordingPostProcessor::class)
class PartnerApiTestConfig {

    @Bean
    @Primary
    fun partnerTestRedisTemplate(): StringRedisTemplate = mockk<StringRedisTemplate>(relaxUnitFun = true).also { it.answerAsEmptyRedis() }

    @Bean
    fun partnerApiFixture(
        environment: Environment,
        transactionManager: PlatformTransactionManager,
        sessionRepository: FindByIndexNameSessionRepository<MapSession>,
        passwordEncoder: PasswordEncoder,
        jsonMapper: JsonMapper,
    ): PartnerApiFixture = PartnerApiFixture(environment, transactionManager, sessionRepository, passwordEncoder, jsonMapper)
}
