package com.media.bus.contract.security.annotation

/**
 * ## Controller 메서드 파라미터에 현재 인증된 MemberPrincipal을 주입하는 어노테이션
 *
 * [CurrentMemberArgumentResolver][com.media.bus.contract.security.resolver.CurrentMemberArgumentResolver]가 처리하며,
 * request attribute에서 MemberPrincipal을 꺼내 파라미터에 바인딩합니다.
 *
 * 회원 정보가 없으면 `NoAuthenticationException`(401)이 발생합니다.
 * 인증 필터는 공개 API에 회원 정보를 넣지 않으므로, 로그인이 필요한 API에서만 씁니다.
 *
 * 사용 예)
 * ```kotlin
 * fun myApi(@CurrentMember principal: MemberPrincipal) { ... }
 * ```
 */
@Target(AnnotationTarget.VALUE_PARAMETER)
@Retention(AnnotationRetention.RUNTIME)
annotation class CurrentMember
