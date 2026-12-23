package com.media.bus.app.architecture

import com.media.bus.contract.entity.member.MemberCategory
import com.media.bus.contract.entity.member.MemberType
import com.media.bus.contract.entity.member.Permission
import com.media.bus.contract.security.annotation.Authorize
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.springframework.context.annotation.ClassPathScanningCandidateComponentProvider
import org.springframework.core.annotation.AnnotatedElementUtils
import org.springframework.core.type.filter.AnnotationTypeFilter
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController
import java.lang.reflect.AnnotatedElement
import java.lang.reflect.Method

/** 파트너 API와 새 관리자 경로의 권한 규칙. 아직 API가 없는 경로는 통과한다 */
@DisplayName("파트너 부킹 웹 표면")
class PartnerWebSurfaceSpecTest {

    private data class Handler(
        val controller: Class<*>,
        val method: Method,
        val paths: List<String>,
    ) {

        fun isUnder(prefix: String): Boolean = paths.any { it == prefix || it.startsWith("$prefix/") }

        override fun toString(): String = "${controller.simpleName}.${method.name} $paths"
    }

    private val handlers: List<Handler> by lazy {
        val scanner = ClassPathScanningCandidateComponentProvider(false).apply {
            addIncludeFilter(AnnotationTypeFilter(RestController::class.java))
        }
        scanner.findCandidateComponents("com.media.bus")
            .map { Class.forName(it.beanClassName) }
            .flatMap(::handlersOf)
    }

    @Test
    fun `지금 있는 컨트롤러를 실제로 찾았다`() {
        assertThat(handlers.map { it.controller.simpleName }).contains("AdminSalesController", "ReservationController", "StopController")
    }

    @Test
    fun `파트너 API 핸들러는 모두 @Authorize를 가진다`() {
        val missing = handlers.filter { it.isUnder("/api/v1/partner") && effectiveAuthorize(it.controller, it.method) == null }

        assertThat(missing).isEmpty()
    }

    @ParameterizedTest
    @CsvSource(
        "파트너 계정, /api/v1/admin/sales/agency/{}/accounts",
        "판매 구역, /api/v1/admin/sales/zone",
        "부킹 관리, /api/v1/admin/reservation/partner-bookings",
        "등급표, /api/v1/admin/stop/grade-tables",
        "노선정류소, /api/v1/admin/stop/route-file",
        "관리 대상 정류장, /api/v1/admin/stop/managed",
        "기존 판매분, /api/v1/admin/contract/existing-sales",
        "계약 대상, /api/v1/admin/reservation/contract-targets",
        "등급별 단가, /api/v1/admin/stop/grade-prices",
    )
    fun `새 관리자 API는 최고 관리자와 개발자 관리자의 관리 권한만 받는다`(name: String, prefix: String) {
        val loose = handlers.filter { it.isUnder(prefix) && !isManagersOnly(effectiveAuthorize(it.controller, it.method)) }

        assertThat(loose).describedAs(name).isEmpty()
    }

    @Test
    fun `권한 규칙은 조건이 하나라도 다르면 걸러낸다`() {
        val allowed = AuthorizeSamples::class.java.declaredMethods
            .filter { isManagersOnly(effectiveAuthorize(AuthorizeSamples::class.java, it)) }
            .map { it.name }

        assertThat(allowed).containsExactly("managersOnly")
    }

    private fun isManagersOnly(authorize: Authorize?): Boolean =
        authorize != null &&
            authorize.categories.isEmpty() &&
            authorize.types.toSet() == setOf(MemberType.ADMIN_MASTER, MemberType.ADMIN_DEVELOPER) &&
            Permission.MANAGE in authorize.permissions

    /** 런타임 인가와 같은 규칙으로, 메서드에 있으면 클래스 것을 무시한다 */
    private fun effectiveAuthorize(controller: Class<*>, method: Method): Authorize? =
        AnnotatedElementUtils.findMergedAnnotation(method, Authorize::class.java)
            ?: AnnotatedElementUtils.findMergedAnnotation(controller, Authorize::class.java)

    private fun handlersOf(controller: Class<*>): List<Handler> {
        val classPaths = mappingPaths(controller).ifEmpty { listOf("") }

        return controller.declaredMethods
            .filter { AnnotatedElementUtils.hasAnnotation(it, RequestMapping::class.java) }
            .map { method ->
                val methodPaths = mappingPaths(method).ifEmpty { listOf("") }
                Handler(controller, method, classPaths.flatMap { c -> methodPaths.map { m -> (c + m).replace(PATH_VARIABLE, "{}") } })
            }
    }

    private fun mappingPaths(element: AnnotatedElement): List<String> {
        val mapping = AnnotatedElementUtils.findMergedAnnotation(element, RequestMapping::class.java) ?: return emptyList()

        return (mapping.path.toList() + mapping.value.toList()).distinct()
    }

    /** 규칙 판정을 확인하는 표본. 컨트롤러가 아니라 앱에 등록되지 않는다 */
    private class AuthorizeSamples {

        @Authorize(types = [MemberType.ADMIN_MASTER, MemberType.ADMIN_DEVELOPER], permissions = [Permission.MANAGE])
        fun managersOnly() = Unit

        fun withoutAuthorize() = Unit

        @Authorize(types = [MemberType.ADMIN_MASTER, MemberType.ADMIN_DEVELOPER])
        fun withoutManage() = Unit

        @Authorize(types = [MemberType.ADMIN_MASTER], permissions = [Permission.MANAGE])
        fun masterOnly() = Unit

        @Authorize(categories = [MemberCategory.ADMIN], permissions = [Permission.MANAGE])
        fun everyAdmin() = Unit

        @Authorize(
            categories = [MemberCategory.PARTNER],
            types = [MemberType.ADMIN_MASTER, MemberType.ADMIN_DEVELOPER],
            permissions = [Permission.MANAGE],
        )
        fun withPartner() = Unit
    }

    private companion object {

        val PATH_VARIABLE = Regex("""\{[^}]+}""")
    }
}
