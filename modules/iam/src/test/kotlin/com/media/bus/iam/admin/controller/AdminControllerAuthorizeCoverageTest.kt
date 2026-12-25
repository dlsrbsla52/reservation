package com.media.bus.iam.admin.controller

import com.media.bus.contract.entity.member.MemberType
import com.media.bus.contract.entity.member.Permission
import com.media.bus.contract.security.annotation.Authorize
import com.media.bus.contract.security.annotation.effectiveAuthorize
import com.media.bus.iam.sales.controller.AdminCommissionPolicyController
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.context.annotation.ClassPathScanningCandidateComponentProvider
import org.springframework.core.annotation.AnnotatedElementUtils
import org.springframework.core.type.filter.AnnotationTypeFilter
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController

/** `/api/v1/admin` 하위 컨트롤러의 **인가 누락을 빌드 단계에서 막는** 테스트. */
class AdminControllerAuthorizeCoverageTest {

    private val adminControllers: List<Class<*>> =
        ClassPathScanningCandidateComponentProvider(false)
            .apply { addIncludeFilter(AnnotationTypeFilter(RestController::class.java)) }
            .findCandidateComponents("com.media.bus.iam")
            .map { Class.forName(it.beanClassName) }
            .filter { clazz -> classPaths(clazz).any { it.startsWith("/api/v1/admin") } }

    private fun classPaths(clazz: Class<*>): List<String> =
        AnnotatedElementUtils.findMergedAnnotation(clazz, RequestMapping::class.java)
            ?.let { (it.path + it.value).toList() }
            .orEmpty()

    @Test
    fun `admin 컨트롤러를 스캔한다`() {
        assertThat(adminControllers).hasSizeGreaterThanOrEqualTo(7)
    }

    @Test
    fun `admin 핸들러 메서드는 모두 Authorize 가 적용된다`() {
        val missing = adminControllers.flatMap { clazz ->
            val classLevel = AnnotatedElementUtils.hasAnnotation(clazz, Authorize::class.java)
            clazz.declaredMethods
                .filter { AnnotatedElementUtils.hasAnnotation(it, RequestMapping::class.java) }
                .filterNot { classLevel || AnnotatedElementUtils.hasAnnotation(it, Authorize::class.java) }
                .map { "${clazz.simpleName}.${it.name}" }
        }

        assertThat(missing).describedAs("@Authorize 가 없는 admin 핸들러").isEmpty()
    }

    @Test
    fun `권한 관리와 관리자 계정과 계약 금액과 요율 등록은 최고 관리자만 쓴다`() {
        val masterControllers =
            listOf(AdminAuthorizationController::class.java, AdminMemberController::class.java, AdminContractPricingController::class.java)
        val handlers = masterControllers.flatMap { clazz ->
            clazz.declaredMethods.filter { AnnotatedElementUtils.hasAnnotation(it, RequestMapping::class.java) }
        } + AdminCommissionPolicyController::class.java.declaredMethods.filter { it.isAnnotationPresent(PostMapping::class.java) }
        val loose = handlers.filterNot { handler ->
            val authorize = effectiveAuthorize(handler, handler.declaringClass)

            authorize != null &&
                authorize.categories.isEmpty() &&
                authorize.types.toList() == listOf(MemberType.ADMIN_MASTER) &&
                Permission.MANAGE in authorize.permissions
        }

        assertThat(handlers.map { it.declaringClass }.toSet()).hasSize(4)
        assertThat(loose.map { "${it.declaringClass.simpleName}.${it.name}" }).isEmpty()
    }
}
