package com.media.bus.common.autoconfigure

import com.media.bus.common.logging.AccessLoggingFilter
import com.media.bus.common.logging.MdcLoggingFilter
import org.springframework.boot.autoconfigure.AutoConfiguration
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication
import org.springframework.boot.web.servlet.FilterRegistrationBean
import org.springframework.context.annotation.Bean
import org.springframework.core.Ordered

@AutoConfiguration
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
class CommonLoggingAutoConfiguration {

    /**
     * 요청 ID를 MDC에 주입하는 필터를 등록한다. 회원 ID는 app 인증 필터가 로그인 세션을 확인한 뒤 넣는다.
     *
     * 가장 바깥에 둔다. Spring Session 필터(`HIGHEST_PRECEDENCE + 50`)와 그 앞의 세션 저장소 장애 필터보다 먼저 시작해야,
     * 세션 저장소 장애처럼 바깥 필터가 남기는 로그에도 `requestId`·`memberId`가 붙는다.
     */
    @Bean
    fun mdcLoggingFilter(): FilterRegistrationBean<MdcLoggingFilter> =
        FilterRegistrationBean(MdcLoggingFilter()).apply {
            order = MDC_FILTER_ORDER
            addUrlPatterns("/*")
        }

    /**
     * 액세스 로깅 필터를 MDC 필터 다음 순서로 등록한다.
     * `+300` 으로 `MdcLoggingFilter` 보다 늦게 시작 → MDC 컨텍스트 안에서 실행되어
     * `requestId` / `memberId` 가 액세스 로그에도 함께 출력된다.
     */
    @Bean
    fun accessLoggingFilter(): FilterRegistrationBean<AccessLoggingFilter> =
        FilterRegistrationBean(AccessLoggingFilter()).apply {
            order = Ordered.HIGHEST_PRECEDENCE + 300
            addUrlPatterns("/*")
        }

    companion object {

        /** MDC 필터 순서. 다른 모든 필터보다 앞이어야 한다. */
        const val MDC_FILTER_ORDER = Ordered.HIGHEST_PRECEDENCE + 10
    }
}
