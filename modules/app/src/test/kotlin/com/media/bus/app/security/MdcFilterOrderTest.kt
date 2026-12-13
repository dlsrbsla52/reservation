package com.media.bus.app.security

import com.media.bus.common.autoconfigure.CommonLoggingAutoConfiguration
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.springframework.session.web.http.SessionRepositoryFilter

@DisplayName("MDC 필터 순서")
class MdcFilterOrderTest {

    @Test
    fun `요청 ID 필터는 세션 저장소 장애 필터보다 바깥에서 돈다`() {
        val sessionStoreFailureFilterOrder = SessionRepositoryFilter.DEFAULT_ORDER - 1

        assertThat(CommonLoggingAutoConfiguration.MDC_FILTER_ORDER).isLessThan(sessionStoreFailureFilterOrder)
    }
}
