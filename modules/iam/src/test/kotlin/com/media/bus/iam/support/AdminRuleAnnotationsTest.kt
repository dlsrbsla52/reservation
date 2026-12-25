package com.media.bus.iam.support

import com.media.bus.common.exceptions.NoAuthenticationException
import com.media.bus.common.exceptions.NoAuthorizationException
import com.media.bus.contract.entity.member.MemberCategory
import com.media.bus.contract.entity.member.MemberType
import com.media.bus.contract.entity.member.Permission
import com.media.bus.contract.security.LoginSite
import com.media.bus.contract.security.MemberPrincipal
import com.media.bus.contract.security.annotation.Authorize
import com.media.bus.contract.security.interceptor.AuthorizeHandlerInterceptor
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.mock.web.MockHttpServletResponse
import org.springframework.web.method.HandlerMethod
import java.util.*

@DisplayName("ManagersOnly·MasterOnly 인가 규칙 테스트")
class AdminRuleAnnotationsTest {

    @ManagersOnly
    class ManagersOnlyClass {

        fun inherited() = Unit

        @MasterOnly
        fun masterOnly() = Unit

        @Authorize(categories = [MemberCategory.ADMIN], permissions = [Permission.WRITE])
        fun adminWrite() = Unit
    }

    @MasterOnly
    class MasterOnlyClass {

        fun inherited() = Unit
    }

    class MethodRules {

        @ManagersOnly
        fun managersOnly() = Unit

        @MasterOnly
        fun masterOnly() = Unit
    }

    private data class Login(
        val memberType: MemberType,
        val permissions: Set<Permission>,
        val site: LoginSite,
    )

    private val interceptor = AuthorizeHandlerInterceptor()

    private val managersOnlyHandlers = listOf(
        HandlerMethod(ManagersOnlyClass(), "inherited"),
        HandlerMethod(MethodRules(), "managersOnly"),
    )
    private val masterOnlyHandlers = listOf(
        HandlerMethod(MasterOnlyClass(), "inherited"),
        HandlerMethod(MethodRules(), "masterOnly"),
    )

    private val withoutManage = setOf(Permission.READ, Permission.WRITE, Permission.DELETE)
    private val permissionSets =
        listOf(emptySet(), withoutManage, setOf(Permission.MANAGE), withoutManage + Permission.MANAGE) +
            withoutManage.map { setOf(it) }

    private val allLogins = MemberType.entries.flatMap { memberType ->
        permissionSets.flatMap { permissions -> LoginSite.entries.map { Login(memberType, permissions, it) } }
    }

    private fun authorize(handler: HandlerMethod, login: Login?): Boolean {
        val request = MockHttpServletRequest()
        login?.let {
            request.setAttribute(
                MemberPrincipal.REQUEST_ATTRIBUTE_KEY,
                MemberPrincipal(UUID.randomUUID(), it.memberType, true, it.permissions, it.site),
            )
        }

        return interceptor.preHandle(request, MockHttpServletResponse(), handler)
    }

    private fun isAllowed(handler: HandlerMethod, login: Login): Boolean = try {
        authorize(handler, login)
    } catch (_: NoAuthorizationException) {
        false
    }

    private fun assertOnlyManageOnAdminSite(handler: HandlerMethod, vararg memberTypes: MemberType) {
        val expected = allLogins.filter {
            it.memberType in memberTypes && Permission.MANAGE in it.permissions && it.site == LoginSite.ADMIN
        }

        assertThat(allLogins.filter { isAllowed(handler, it) })
            .describedAs("$handler 를 통과한 로그인")
            .containsExactlyElementsOf(expected)
    }

    @Test
    fun `ManagersOnly는 관리자 사이트로 로그인하고 MANAGE를 가진 마스터와 개발자만 통과시킨다`() {
        managersOnlyHandlers.forEach {
            assertOnlyManageOnAdminSite(it, MemberType.ADMIN_MASTER, MemberType.ADMIN_DEVELOPER)
        }
    }

    @Test
    fun `MasterOnly는 관리자 사이트로 로그인하고 MANAGE를 가진 마스터만 통과시킨다`() {
        masterOnlyHandlers.forEach { assertOnlyManageOnAdminSite(it, MemberType.ADMIN_MASTER) }
    }

    @Test
    fun `회원 정보가 없으면 인증 예외가 난다`() {
        (managersOnlyHandlers + masterOnlyHandlers).forEach { handler ->
            assertThrows<NoAuthenticationException> { authorize(handler, null) }
        }
    }

    @Test
    fun `클래스가 ManagersOnly여도 메서드의 MasterOnly가 적용된다`() {
        val handler = HandlerMethod(ManagersOnlyClass(), "masterOnly")
        val developer = Login(MemberType.ADMIN_DEVELOPER, setOf(Permission.MANAGE), LoginSite.ADMIN)

        assertThrows<NoAuthorizationException> { authorize(handler, developer) }
        assertThat(authorize(handler, developer.copy(memberType = MemberType.ADMIN_MASTER))).isTrue()
    }

    @Test
    fun `클래스가 ManagersOnly여도 메서드의 Authorize가 적용된다`() {
        val handler = HandlerMethod(ManagersOnlyClass(), "adminWrite")
        val adminUser = Login(MemberType.ADMIN_USER, setOf(Permission.WRITE), LoginSite.ADMIN)

        assertThat(authorize(handler, adminUser)).isTrue()
        assertThrows<NoAuthorizationException> { authorize(handler, adminUser.copy(permissions = setOf(Permission.READ))) }
    }

    @Test
    fun `두 어노테이션은 파라미터가 없다`() {
        assertThat(ManagersOnly::class.java.declaredMethods).isEmpty()
        assertThat(MasterOnly::class.java.declaredMethods).isEmpty()
    }
}
