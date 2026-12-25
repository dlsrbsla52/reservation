package com.media.bus.app.architecture

import com.media.bus.contract.entity.member.MemberCategory
import com.media.bus.contract.entity.member.MemberType
import com.media.bus.contract.entity.member.Permission
import com.media.bus.contract.security.annotation.effectiveAuthorize
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.springframework.context.annotation.ClassPathScanningCandidateComponentProvider
import org.springframework.core.annotation.AnnotatedElementUtils
import org.springframework.core.type.filter.AnnotationTypeFilter
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController
import java.lang.reflect.AnnotatedElement

/** 관리자 핸들러의 권한 조건. 목록에 없는 핸들러는 모두 `@ManagersOnly`와 같아야 하고, 목록의 핸들러는 적힌 조건과 같아야 한다 */
@DisplayName("관리자 API 권한 허용 목록")
class AdminAuthorizeAllowListTest {

    /** 핸들러에 적용되는 권한 조건 */
    private data class Rule(
        val categories: Set<MemberCategory>,
        val types: Set<MemberType>,
        val permissions: Set<Permission>,
    )

    private val actual: List<Pair<String, Rule?>> by lazy {
        val scanner = ClassPathScanningCandidateComponentProvider(false).apply {
            addIncludeFilter(AnnotationTypeFilter(RestController::class.java))
        }
        scanner.findCandidateComponents("com.media.bus")
            .map { Class.forName(it.beanClassName) }
            .flatMap(::adminHandlersOf)
    }

    @Test
    fun `목록에 없는 관리자 핸들러는 최고 관리자와 개발자 관리자의 관리 권한만 받고 목록의 핸들러는 적힌 조건 그대로다`() {
        val different = actual.filter { (name, rule) -> rule != (LISTED[name] ?: MANAGERS) }

        assertThat(different).isEmpty()
    }

    @Test
    fun `목록의 핸들러는 모두 실제로 있다`() {
        assertThat(actual.map { it.first }).containsAll(LISTED.keys)
    }

    private fun adminHandlersOf(controller: Class<*>): List<Pair<String, Rule?>> {
        val classPaths = mappingPaths(controller).ifEmpty { listOf("") }

        return controller.declaredMethods
            .filter { AnnotatedElementUtils.hasAnnotation(it, RequestMapping::class.java) }
            .filter { method ->
                val methodPaths = mappingPaths(method).ifEmpty { listOf("") }
                classPaths.any { c -> methodPaths.any { m -> "$c$m/".startsWith("$ADMIN_PREFIX/") } }
            }
            .map { method ->
                val rule = effectiveAuthorize(method, controller)
                    ?.let { Rule(it.categories.toSet(), it.types.toSet(), it.permissions.toSet()) }
                "${controller.simpleName}.${method.name}" to rule
            }
    }

    private fun mappingPaths(element: AnnotatedElement): List<String> {
        val mapping = AnnotatedElementUtils.findMergedAnnotation(element, RequestMapping::class.java) ?: return emptyList()

        return (mapping.path.toList() + mapping.value.toList()).distinct()
    }

    private companion object {

        const val ADMIN_PREFIX = "/api/v1/admin"

        val MANAGERS = Rule(emptySet(), setOf(MemberType.ADMIN_MASTER, MemberType.ADMIN_DEVELOPER), setOf(Permission.MANAGE))
        val MASTER = Rule(emptySet(), setOf(MemberType.ADMIN_MASTER), setOf(Permission.MANAGE))
        val ADMIN_READ = Rule(setOf(MemberCategory.ADMIN), emptySet(), setOf(Permission.READ))
        val ADMIN_WRITE = Rule(setOf(MemberCategory.ADMIN), emptySet(), setOf(Permission.WRITE))

        val LOOSE = mapOf(
            "AdminInquiryController.list" to ADMIN_READ,
            "AdminInquiryController.get" to ADMIN_READ,
            "AdminInquiryController.changeStatus" to ADMIN_WRITE,
            "AdminInquiryController.delete" to ADMIN_WRITE,
            "AdminUserMemberController.searchUserMembers" to ADMIN_READ,
            "AdminContractController.createContract" to ADMIN_WRITE,
            "AdminContractController.updateContractStatus" to ADMIN_WRITE,
            "AdminContractController.updateContractPaymentStatus" to ADMIN_WRITE,
            "AdminStopPriceController.createSimpleStop" to ADMIN_WRITE,
        )

        val MASTER_ONLY = listOf(
            "AdminAuthorizationController.getRoles",
            "AdminAuthorizationController.getRoleDetail",
            "AdminAuthorizationController.getPermissions",
            "AdminAuthorizationController.getRolePermissions",
            "AdminAuthorizationController.assignPermission",
            "AdminAuthorizationController.revokePermission",
            "AdminAuthorizationController.getMemberRole",
            "AdminAuthorizationController.changeMemberRole",
            "AdminMemberController.createAdminMember",
            "AdminMemberController.findAllMembers",
            "AdminMemberController.searchMembers",
            "AdminMemberController.searchAdminMembers",
            "AdminMemberController.findMemberDetail",
            "AdminMemberController.suspendMember",
            "AdminMemberController.unsuspendMember",
            "AdminMemberController.forceLogout",
            "AdminMemberController.resetPassword",
            "AdminMemberController.findMemberStatusHistory",
            "AdminContractPricingController.getPolicies",
            "AdminContractPricingController.createPolicy",
            "AdminContractPricingController.deletePolicy",
            "AdminCommissionPolicyController.createRateTable",
            "AdminCommissionPolicyController.createPolicyVersions",
            "AdminCommissionPolicyController.createPremiumDistrictVersion",
            "AdminCommissionPolicyController.createAgencyRate",
        )

        val LISTED: Map<String, Rule> = LOOSE + MASTER_ONLY.associateWith { MASTER }
    }
}
