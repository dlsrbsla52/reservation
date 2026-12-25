package com.media.bus.contract.security.interceptor

import com.media.bus.common.exceptions.NoAuthenticationException
import com.media.bus.common.exceptions.NoAuthorizationException
import com.media.bus.contract.entity.member.MemberCategory
import com.media.bus.contract.entity.member.MemberType
import com.media.bus.contract.entity.member.Permission
import com.media.bus.contract.security.LoginSite
import com.media.bus.contract.security.MemberPrincipal
import com.media.bus.contract.security.annotation.Authorize
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.mock.web.MockHttpServletResponse
import org.springframework.web.method.HandlerMethod
import java.util.*

class AuthorizeHandlerInterceptorTest {

    private lateinit var interceptor: AuthorizeHandlerInterceptor
    private lateinit var request: MockHttpServletRequest
    private lateinit var response: MockHttpServletResponse

    @BeforeEach
    fun setUp() {
        interceptor = AuthorizeHandlerInterceptor()
        request = MockHttpServletRequest()
        response = MockHttpServletResponse()
    }

    @Test
    fun `Authorize 어노테이션 없으면 통과`() {
        val handler = handlerMethod("noAnnotation")
        val result = interceptor.preHandle(request, response, handler)
        assertThat(result).isTrue()
    }

    @Test
    fun `principal 없으면 401`() {
        val handler = handlerMethod("adminOnly")
        assertThatThrownBy { interceptor.preHandle(request, response, handler) }
            .isInstanceOf(NoAuthenticationException::class.java)
    }

    @Test
    fun `MEMBER 카테고리 불일치 403`() {
        request.setAttribute(MemberPrincipal.REQUEST_ATTRIBUTE_KEY, principal(MemberType.MEMBER))
        val handler = handlerMethod("adminOnly")
        assertThatThrownBy { interceptor.preHandle(request, response, handler) }
            .isInstanceOf(NoAuthorizationException::class.java)
    }

    @Test
    fun `ADMIN_USER 카테고리 매칭 통과`() {
        request.setAttribute(MemberPrincipal.REQUEST_ATTRIBUTE_KEY, principal(MemberType.ADMIN_USER))
        val handler = handlerMethod("adminOnly")
        val result = interceptor.preHandle(request, response, handler)
        assertThat(result).isTrue()
    }

    @Test
    fun `MEMBER WRITE 권한 없어서 403`() {
        request.setAttribute(
            MemberPrincipal.REQUEST_ATTRIBUTE_KEY,
            principal(MemberType.MEMBER, setOf(Permission.READ)),
        )
        val handler = handlerMethod("requireWrite")
        assertThatThrownBy { interceptor.preHandle(request, response, handler) }
            .isInstanceOf(NoAuthorizationException::class.java)
    }

    @Test
    fun `ADMIN_MASTER WRITE 권한 통과`() {
        request.setAttribute(
            MemberPrincipal.REQUEST_ATTRIBUTE_KEY,
            principal(
                MemberType.ADMIN_MASTER,
                setOf(Permission.READ, Permission.WRITE, Permission.DELETE, Permission.MANAGE),
            ),
        )
        val handler = handlerMethod("requireWrite")
        val result = interceptor.preHandle(request, response, handler)
        assertThat(result).isTrue()
    }

    @Test
    fun `categories types 모두 비어있으면 인증만으로 통과`() {
        request.setAttribute(MemberPrincipal.REQUEST_ATTRIBUTE_KEY, principal(MemberType.MEMBER))
        val handler = handlerMethod("authenticatedOnly")
        val result = interceptor.preHandle(request, response, handler)
        assertThat(result).isTrue()
    }

    @Test
    fun `일반 사이트 로그인은 관리자 카테고리와 MANAGE 단독 규칙을 통과하지 못한다`() {
        val admin = principal(MemberType.ADMIN_MASTER, setOf(Permission.MANAGE))
        request.setAttribute(MemberPrincipal.REQUEST_ATTRIBUTE_KEY, admin.copy(site = LoginSite.USER))
        listOf("adminOnly", "manageOnly", "composedAdmin").forEach { method ->
            assertThatThrownBy { interceptor.preHandle(request, response, handlerMethod(method)) }
                .isInstanceOf(NoAuthorizationException::class.java)
        }
        request.setAttribute(MemberPrincipal.REQUEST_ATTRIBUTE_KEY, admin)
        listOf("adminOnly", "manageOnly", "composedAdmin").forEach { method ->
            assertThat(interceptor.preHandle(request, response, handlerMethod(method))).isTrue()
        }
    }

    @Test
    fun `클래스에만 Authorize가 있으면 클래스 규칙을 적용한다`() {
        val handler = handlerMethod("inherited", StrictClassController())

        assertPasses(principal(MemberType.ADMIN_USER, setOf(Permission.WRITE)), handler)
        assertForbidden(principal(MemberType.ADMIN_USER, setOf(Permission.READ)), handler)
        assertForbidden(principal(MemberType.MEMBER, setOf(Permission.WRITE)), handler)
    }

    @Test
    fun `메서드 규칙이 더 느슨하면 클래스의 카테고리와 권한 조건을 적용하지 않는다`() {
        val member = principal(MemberType.MEMBER)

        assertPasses(member, handlerMethod("looser", StrictClassController()))
        assertForbidden(member, handlerMethod("inherited", StrictClassController()))
    }

    @Test
    fun `메서드 규칙이 더 엄격하면 클래스 규칙을 만족해도 메서드 규칙으로 거절한다`() {
        val member = principal(MemberType.MEMBER)
        val stricter = handlerMethod("stricter", LooseClassController())

        assertPasses(member, handlerMethod("inherited", LooseClassController()))
        assertForbidden(member, stricter)
        assertPasses(principal(MemberType.ADMIN_USER), stricter)
    }

    @Test
    fun `types만 지정하면 같은 ADMIN 카테고리라도 다른 유형은 403`() {
        val handler = handlerMethod("masterTypeOnly")

        assertPasses(principal(MemberType.ADMIN_MASTER), handler)
        assertForbidden(principal(MemberType.ADMIN_USER), handler)
        assertForbidden(principal(MemberType.ADMIN_DEVELOPER), handler)
    }

    @Test
    fun `관리자 types만 지정한 규칙도 일반 사이트 로그인은 403`() {
        assertForbidden(principal(MemberType.ADMIN_MASTER).copy(site = LoginSite.USER), handlerMethod("masterTypeOnly"))
    }

    @Test
    fun `categories와 types를 함께 쓰면 하나만 맞아도 통과하고 둘 다 아니면 403`() {
        val handler = handlerMethod("businessOrMaster")

        assertPasses(principal(MemberType.BUSINESS), handler)
        assertPasses(principal(MemberType.ADMIN_MASTER), handler)
        assertForbidden(principal(MemberType.ADMIN_USER), handler)
        assertForbidden(principal(MemberType.MEMBER), handler)
    }

    @Test
    fun `permissions가 여러 개면 모두 가져야 통과하고 하나라도 없으면 403`() {
        val handler = handlerMethod("requireReadAndWrite")

        assertPasses(principal(MemberType.MEMBER, setOf(Permission.READ, Permission.WRITE)), handler)
        assertForbidden(principal(MemberType.MEMBER, setOf(Permission.READ)), handler)
        assertForbidden(principal(MemberType.MEMBER, setOf(Permission.WRITE)), handler)
    }

    @Test
    fun `MANAGE만 가져도 여러 permissions 조건을 모두 통과한다`() {
        assertPasses(principal(MemberType.ADMIN_MASTER, setOf(Permission.MANAGE)), handlerMethod("requireReadAndWrite"))
    }

    @Test
    fun `USER BUSINESS ADMIN 혼합 규칙은 일반 사이트 로그인도 통과하고 PARTNER는 403`() {
        val handler = handlerMethod("userBusinessAdmin")
        val admin = principal(MemberType.ADMIN_USER)

        assertPasses(principal(MemberType.MEMBER), handler)
        assertPasses(principal(MemberType.BUSINESS), handler)
        assertPasses(admin, handler)
        assertPasses(admin.copy(site = LoginSite.USER), handler)
        assertForbidden(principal(MemberType.PARTNER).copy(site = LoginSite.ADMIN), handler)
    }

    @Test
    fun `HandlerMethod가 아닌 핸들러는 회원 정보 없이도 통과하고 HandlerMethod는 401`() {
        assertThat(interceptor.preHandle(request, response, Any())).isTrue()
        assertThatThrownBy { interceptor.preHandle(request, response, handlerMethod("authenticatedOnly")) }
            .isInstanceOf(NoAuthenticationException::class.java)
    }

    @Test
    fun `클래스에 붙인 합성 어노테이션의 규칙을 적용한다`() {
        val handler = handlerMethod("inherited", ComposedClassController())

        assertPasses(principal(MemberType.ADMIN_USER), handler)
        assertForbidden(principal(MemberType.MEMBER), handler)
    }

    @Test
    fun `메서드의 Authorize가 클래스의 합성 어노테이션을 덮어쓴다`() {
        val handler = handlerMethod("overriddenByAuthorize", ComposedClassController())

        assertPasses(principal(MemberType.MEMBER), handler)
        assertForbidden(principal(MemberType.ADMIN_USER), handler)
    }

    @Test
    fun `메서드의 합성 어노테이션이 클래스의 Authorize를 덮어쓴다`() {
        val admin = principal(MemberType.ADMIN_USER)
        val member = principal(MemberType.MEMBER)
        val inherited = handlerMethod("inherited", UserClassController())
        val overridden = handlerMethod("overriddenByComposed", UserClassController())

        assertPasses(member, inherited)
        assertForbidden(admin, inherited)
        assertPasses(admin, overridden)
        assertForbidden(member, overridden)
    }

    private fun assertPasses(principal: MemberPrincipal, handler: HandlerMethod) {
        request.setAttribute(MemberPrincipal.REQUEST_ATTRIBUTE_KEY, principal)
        assertThat(interceptor.preHandle(request, response, handler)).isTrue()
    }

    private fun assertForbidden(principal: MemberPrincipal, handler: HandlerMethod) {
        request.setAttribute(MemberPrincipal.REQUEST_ATTRIBUTE_KEY, principal)
        assertThatThrownBy { interceptor.preHandle(request, response, handler) }
            .isInstanceOf(NoAuthorizationException::class.java)
    }

    private fun handlerMethod(methodName: String, controller: Any = DummyController()): HandlerMethod {
        val method = controller.javaClass.getMethod(methodName)

        return HandlerMethod(controller, method)
    }

    private fun principal(type: MemberType, permissions: Set<Permission> = emptySet()) =
        MemberPrincipal(UUID.randomUUID(), type, true, permissions, if (type.isAdmin) LoginSite.ADMIN else LoginSite.USER)

    @Suppress("unused")
    class DummyController {

        fun noAnnotation() {}

        @Authorize(permissions = [Permission.MANAGE])
        fun manageOnly() {}

        @AdminRule
        fun composedAdmin() {}

        @Authorize(categories = [MemberCategory.ADMIN])
        fun adminOnly() {}

        @Authorize(permissions = [Permission.WRITE])
        fun requireWrite() {}

        @Authorize
        fun authenticatedOnly() {}

        @Authorize(types = [MemberType.ADMIN_MASTER])
        fun masterTypeOnly() {}

        @Authorize(categories = [MemberCategory.BUSINESS], types = [MemberType.ADMIN_MASTER])
        fun businessOrMaster() {}

        @Authorize(permissions = [Permission.READ, Permission.WRITE])
        fun requireReadAndWrite() {}

        @Authorize(categories = [MemberCategory.USER, MemberCategory.BUSINESS, MemberCategory.ADMIN])
        fun userBusinessAdmin() {}
    }

    /** 클래스 규칙이 관리자와 WRITE 권한을 요구하는 표본 */
    @Authorize(categories = [MemberCategory.ADMIN], permissions = [Permission.WRITE])
    class StrictClassController {

        fun inherited() {}

        @Authorize
        fun looser() {}
    }

    /** 클래스 규칙이 인증만 요구하는 표본 */
    @Authorize
    class LooseClassController {

        fun inherited() {}

        @Authorize(categories = [MemberCategory.ADMIN])
        fun stricter() {}
    }

    /** 합성 어노테이션을 클래스에 붙인 표본 */
    @AdminRule
    class ComposedClassController {

        fun inherited() {}

        @Authorize(categories = [MemberCategory.USER])
        fun overriddenByAuthorize() {}
    }

    /** 클래스의 `@Authorize`를 메서드의 합성 어노테이션이 덮어쓰는 표본 */
    @Authorize(categories = [MemberCategory.USER])
    class UserClassController {

        fun inherited() {}

        @AdminRule
        fun overriddenByComposed() {}
    }

    @Target(AnnotationTarget.FUNCTION, AnnotationTarget.CLASS)
    @Retention(AnnotationRetention.RUNTIME)
    @Authorize(categories = [MemberCategory.ADMIN])
    annotation class AdminRule
}
