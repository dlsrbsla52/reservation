package com.media.bus.contract.security.resolver

import com.media.bus.common.exceptions.NoAuthenticationException
import com.media.bus.contract.security.MemberPrincipal
import com.media.bus.contract.security.annotation.CurrentMember
import jakarta.servlet.http.HttpServletRequest
import org.springframework.core.MethodParameter
import org.springframework.web.bind.support.WebDataBinderFactory
import org.springframework.web.context.request.NativeWebRequest
import org.springframework.web.method.support.HandlerMethodArgumentResolver
import org.springframework.web.method.support.ModelAndViewContainer

/**
 * ## @CurrentMember 어노테이션이 붙은 MemberPrincipal 파라미터를 주입하는 ArgumentResolver
 *
 * `app`의 세션 인증 필터가 request attribute에 저장한 MemberPrincipal을 꺼내
 * Controller 파라미터에 바인딩합니다.
 *
 * 회원 정보가 없으면 `NoAuthenticationException`(401)이 발생합니다.
 */
class CurrentMemberArgumentResolver : HandlerMethodArgumentResolver {

    override fun supportsParameter(parameter: MethodParameter): Boolean =
        parameter.hasParameterAnnotation(CurrentMember::class.java) &&
            MemberPrincipal::class.java.isAssignableFrom(parameter.parameterType)

    override fun resolveArgument(
        parameter: MethodParameter,
        mavContainer: ModelAndViewContainer?,
        webRequest: NativeWebRequest,
        binderFactory: WebDataBinderFactory?,
    ): MemberPrincipal {
        val request = webRequest.nativeRequest as HttpServletRequest

        return request.getAttribute(MemberPrincipal.REQUEST_ATTRIBUTE_KEY) as? MemberPrincipal
            ?: throw NoAuthenticationException()
    }
}
