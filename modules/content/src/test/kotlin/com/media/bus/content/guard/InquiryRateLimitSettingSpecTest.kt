package com.media.bus.content.guard

import com.media.bus.common.exceptions.BusinessException
import com.media.bus.common.exceptions.ServiceException
import com.media.bus.content.result.ContentResult
import io.mockk.Called
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.catchThrowable
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import org.springframework.boot.context.properties.EnableConfigurationProperties
import org.springframework.boot.context.properties.bind.validation.BindValidationException
import org.springframework.boot.test.context.runner.ApplicationContextRunner
import org.springframework.context.annotation.Configuration
import org.springframework.data.redis.RedisConnectionFailureException
import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.data.redis.core.script.RedisScript
import org.springframework.http.HttpStatus
import java.time.Duration

/** 문의 호출 제한의 설정 검증과 한도·장애 응답을 확인한다 */
@DisplayName("문의 호출 제한 설정")
class InquiryRateLimitSettingSpecTest {

    @Nested
    @DisplayName("설정 바인딩")
    inner class Binding {

        private val runner = ApplicationContextRunner().withUserConfiguration(PropertiesConfig::class.java)

        @ParameterizedTest
        @ValueSource(strings = ["rate-limit=0", "rate-limit=-1", "rate-window=999ms", "rate-window=0s", "rate-window=-1s"])
        fun `한도가 0 이하이거나 시간 창이 1초보다 짧으면 바인딩 검증에 실패해 기동하지 않는다`(setting: String) {
            runner.withPropertyValues("content.inquiry.$setting").run {
                assertThat(it.startupFailure).isNotNull().hasRootCauseInstanceOf(BindValidationException::class.java)
            }
        }

        @Test
        fun `설정이 없으면 기본값으로 기동한다`() {
            runner.run {
                assertThat(it.startupFailure).isNull()
                assertThat(it.getBean(InquiryProperties::class.java)).isEqualTo(InquiryProperties())
            }
        }

        @Test
        fun `허용하는 가장 작은 값으로도 기동한다`() {
            runner.withPropertyValues("content.inquiry.rate-limit=1", "content.inquiry.rate-window=1s").run {
                assertThat(it.startupFailure).isNull()
                val properties = it.getBean(InquiryProperties::class.java)
                assertThat(properties.rateLimit).isEqualTo(1)
                assertThat(properties.rateWindow).isEqualTo(Duration.ofSeconds(1))
            }
        }
    }

    @Nested
    @DisplayName("한도와 장애")
    inner class Limit {

        private val redis = mockk<StringRedisTemplate>()
        private val limiter = InquiryRateLimiter(redis, InquiryProperties(rateLimit = 5, rateWindow = Duration.ofMinutes(10)))

        private fun execute() = every { redis.execute(any<RedisScript<Long>>(), any<List<String>>(), "5", "600") }

        @Test
        fun `코드로 만든 한도 0은 Redis를 부르지 않고 통과한다`() {
            assertThat(catchThrowable { InquiryRateLimiter(redis, InquiryProperties(rateLimit = 0)).check(IP) }).isNull()

            verify { redis wasNot Called }
        }

        @Test
        fun `한도를 넘으면 429와 문의 한도 초과 코드다`() {
            execute() returns 0L

            assertThat(catchThrowable { limiter.check(IP) }).isInstanceOfSatisfying(BusinessException::class.java) {
                assertThat(it.httpStatus).isEqualTo(HttpStatus.TOO_MANY_REQUESTS)
                assertThat(it.result.code).isEqualTo("W0014")
            }
        }

        @Test
        fun `Redis 장애는 원인을 남긴 500 문의 제한 확인 불가다`() {
            val failure = RedisConnectionFailureException("테스트 장애")
            execute() throws failure

            assertThat(catchThrowable { limiter.check(IP) }).isInstanceOfSatisfying(ServiceException::class.java) {
                assertUnavailable(it)
                assertThat(it).hasRootCause(failure)
            }
        }

        @Test
        fun `스크립트가 null을 돌려줘도 500 문의 제한 확인 불가다`() {
            execute() returns null

            assertThat(catchThrowable { limiter.check(IP) }).isInstanceOfSatisfying(ServiceException::class.java, ::assertUnavailable)
        }

        private fun assertUnavailable(error: ServiceException) {
            assertThat(error.httpStatus).isEqualTo(HttpStatus.INTERNAL_SERVER_ERROR)
            assertThat(error.result).isEqualTo(ContentResult.INQUIRY_RATE_LIMIT_UNAVAILABLE)
            assertThat(error.result.code).isEqualTo("W0015")
        }
    }

    @Configuration(proxyBeanMethods = false)
    @EnableConfigurationProperties(InquiryProperties::class)
    class PropertiesConfig

    private companion object {

        const val IP = "203.0.113.7"
    }
}
