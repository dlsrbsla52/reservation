package com.media.bus.content.guard

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import org.springframework.boot.context.properties.EnableConfigurationProperties
import org.springframework.boot.context.properties.bind.validation.BindValidationException
import org.springframework.boot.test.context.runner.ApplicationContextRunner
import org.springframework.context.annotation.Configuration
import java.time.Duration

/** 문의 보관 기간이 하루보다 짧으면 기동하지 않는지 확인한다 */
@DisplayName("문의 보관 기간 설정")
class InquiryRetentionSettingSpecTest {

    private val runner = ApplicationContextRunner().withUserConfiguration(PropertiesConfig::class.java)

    @ParameterizedTest
    @ValueSource(strings = ["0", "-1d", "90", "23h"])
    fun `보관 기간이 하루보다 짧으면 바인딩 검증에 실패해 기동하지 않는다`(retention: String) {
        runner.withPropertyValues("content.inquiry.retention=$retention").run {
            assertThat(it.startupFailure).isNotNull().hasRootCauseInstanceOf(BindValidationException::class.java)
        }
    }

    @Test
    fun `보관 기간이 하루면 기동한다`() {
        runner.withPropertyValues("content.inquiry.retention=1d").run {
            assertThat(it.startupFailure).isNull()
            assertThat(it.getBean(InquiryProperties::class.java).retention).isEqualTo(Duration.ofDays(1))
        }
    }

    @Test
    fun `보관 기간을 정하지 않으면 기본값 90일로 기동한다`() {
        runner.run {
            assertThat(it.startupFailure).isNull()
            assertThat(it.getBean(InquiryProperties::class.java).retention).isEqualTo(Duration.ofDays(90))
        }
    }

    @Configuration(proxyBeanMethods = false)
    @EnableConfigurationProperties(InquiryProperties::class)
    class PropertiesConfig
}
