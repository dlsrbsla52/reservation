package com.media.bus.app.configuration

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.springframework.boot.env.YamlPropertySourceLoader
import org.springframework.core.io.ClassPathResource

/** DB가 응답 없이 멈췄을 때 연결 확인이 연결 대기 시간을 넘기지 않는지 설정 파일로 확인한다 */
@DisplayName("DB 연결 확인 시간 설정")
class DatabaseWaitSettingTest {

    private val settings = YamlPropertySourceLoader().load("application.yml", ClassPathResource("application.yml"))

    @Test
    fun `풀에서 꺼낸 연결을 확인하는 시간은 연결을 기다리는 시간보다 짧다`() {
        assertThat(millisOf("validation-timeout")).isPositive().isLessThan(millisOf("connection-timeout"))
    }

    private fun millisOf(name: String): Long =
        settings.firstNotNullOf { it.getProperty("spring.datasource.hikari.$name") }.toString().toLong()
}
