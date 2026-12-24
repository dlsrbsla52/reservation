package com.media.bus.contract.security.annotation

import com.media.bus.contract.entity.member.MemberCategory
import com.media.bus.contract.entity.member.MemberType
import com.media.bus.contract.entity.member.Permission
import org.springframework.core.annotation.AnnotatedElementUtils
import java.lang.reflect.Method

/**
 * ## 선언적 인가 어노테이션
 *
 * [AuthorizeHandlerInterceptor][com.media.bus.contract.security.interceptor.AuthorizeHandlerInterceptor]가
 * preHandle 단계에서 평가합니다.
 *
 * 평가 규칙:
 * - categories + types 모두 비어있으면 "인증된 사용자면 통과"
 * - categories / types 는 OR 조건: 하나라도 매칭이면 통과
 * - permissions 는 AND 조건: 전부 보유해야 통과 (MANAGE 보유자는 모든 권한 조건을 통과)
 * - 관리자만 허용하는 조건이거나 permissions에 MANAGE가 있으면 관리자 사이트 로그인도 필요([requiresAdminSite])
 * - 클래스 레벨 + 메서드 레벨 동시 존재 시 메서드 레벨 우선(override, [effectiveAuthorize])
 *
 * 사용 예)
 * ```kotlin
 * @Authorize(categories = [MemberCategory.ADMIN], permissions = [Permission.WRITE])
 * ```
 */
@Target(AnnotationTarget.FUNCTION, AnnotationTarget.CLASS, AnnotationTarget.ANNOTATION_CLASS)
@Retention(AnnotationRetention.RUNTIME)
@MustBeDocumented
annotation class Authorize(
    /** 허용할 회원 카테고리 목록 (OR 조건) */
    val categories: Array<MemberCategory> = [],
    /** 허용할 회원 유형 목록 (OR 조건, categories와도 OR) */
    val types: Array<MemberType> = [],
    /** 필수 권한 목록 (AND 조건) */
    val permissions: Array<Permission> = [],
)

/** 관리자 전용 조건과 MANAGE 권한은 URL과 무관하게 관리자 사이트 로그인을 요구한다. */
fun Authorize.requiresAdminSite(): Boolean =
    Permission.MANAGE in permissions ||
        (
            (categories.isNotEmpty() || types.isNotEmpty()) &&
                categories.all { it == MemberCategory.ADMIN } && types.all { it.isAdmin }
            )

/**
 * 핸들러에 실제로 적용되는 `@Authorize`를 찾는다. 합성 어노테이션도 찾는다.
 * 메서드에 있으면 클래스 것을 무시하고, 둘 다 없으면 null이다.
 * 인터셉터와 아키텍처 테스트가 같은 규칙을 쓰도록 함께 부른다.
 */
fun effectiveAuthorize(method: Method, beanType: Class<*>): Authorize? =
    AnnotatedElementUtils.findMergedAnnotation(method, Authorize::class.java)
        ?: AnnotatedElementUtils.findMergedAnnotation(beanType, Authorize::class.java)
