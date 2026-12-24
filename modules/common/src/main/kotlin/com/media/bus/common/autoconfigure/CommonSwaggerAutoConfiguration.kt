package com.media.bus.common.autoconfigure

import io.swagger.v3.oas.models.Components
import io.swagger.v3.oas.models.OpenAPI
import io.swagger.v3.oas.models.info.Info
import io.swagger.v3.oas.models.security.SecurityRequirement
import io.swagger.v3.oas.models.security.SecurityScheme
import org.springframework.boot.autoconfigure.AutoConfiguration
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass
import org.springframework.context.annotation.Bean

/**
 * ## Swagger(OpenAPI) 설정
 */
@AutoConfiguration
@ConditionalOnClass(OpenAPI::class)
class CommonSwaggerAutoConfiguration {

    companion object {

        private const val SITE_HEADER_SCHEME = "SiteHeader"
        private const val SITE_HEADER = "X-Site"
    }

    @Bean
    fun customOpenAPI(): OpenAPI =
        OpenAPI()
            .info(
                Info()
                    .title("API")
                    .description("API 명세서")
                    .version("v1.0.0"),
            )
            // 로그인 세션은 HttpOnly 쿠키라 브라우저가 알아서 보낸다. 문서에서는 사이트 구분 헤더(user/admin)만 입력받는다.
            .addSecurityItem(SecurityRequirement().addList(SITE_HEADER_SCHEME))
            .components(
                Components()
                    .addSecuritySchemes(
                        SITE_HEADER_SCHEME,
                        SecurityScheme()
                            .name(SITE_HEADER)
                            .type(SecurityScheme.Type.APIKEY)
                            .`in`(SecurityScheme.In.HEADER)
                            .description("로그인한 사이트. 일반 사이트는 user, 관리자 사이트는 admin"),
                    ),
            )
}
