package com.media.bus.app.security

import com.media.bus.app.web.BusAppContextTest
import com.media.bus.common.logging.AccessLoggingFilter
import com.media.bus.contract.security.annotation.CurrentMember
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.web.method.HandlerMethod
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping
import kotlin.reflect.KClass
import kotlin.reflect.KParameter
import kotlin.reflect.KType
import kotlin.reflect.KVisibility
import kotlin.reflect.full.hasAnnotation
import kotlin.reflect.full.memberProperties
import kotlin.reflect.full.valueParameters
import kotlin.reflect.jvm.kotlinFunction

/** 이름·연락처·이메일·메모·로그인 아이디·사업자등록번호를 주고받는 API가 접근 로그의 개인정보 경로에서 빠지지 않게 막는다 */
@BusAppContextTest
@DisplayName("개인정보 경로 목록")
class PersonalDataPathCoverageTest {

    @Autowired
    @Qualifier("requestMappingHandlerMapping")
    private lateinit var handlerMapping: RequestMappingHandlerMapping

    private data class Finding(
        val path: String,
        val field: String,
    )

    private val findings: Set<Finding> by lazy {
        handlerMapping.handlerMethods
            .filterValues { it.beanType.name.startsWith(BASE_PACKAGE) }
            .flatMap { (mapping, handler) ->
                val fields = personalFieldsOf(handler)
                mapping.patternValues.flatMap { path -> fields.map { Finding(path, it) } }
            }
            .toSet()
    }

    private val unlisted: List<Finding> by lazy { findings.filterNot { AccessLoggingFilter.isPersonalDataPath(it.path) } }

    @Test
    fun `개인정보 필드를 주고받는 경로는 모두 개인정보 경로다`() {
        val missing = unlisted.filterNot { it.field in EXCEPTIONS }

        assertThat(missing)
            .describedAs("AccessLoggingFilter.PERSONAL_DATA_PATHS에 경로를 추가한다. 개인정보가 아닌 필드면 이유가 맞는 예외 목록에 넣는다")
            .isEmpty()
    }

    @Test
    fun `예외 목록에는 지금도 예외가 필요한 필드만 있다`() {
        assertThat(EXCEPTIONS - unlisted.map { it.field }.toSet())
            .describedAs("필드가 없어졌거나 경로가 개인정보 경로가 되어 필요 없는 예외")
            .isEmpty()
    }

    @Test
    fun `검사기는 요청 본문과 응답과 목록 안쪽과 요청 파라미터의 필드를 찾는다`() {
        assertThat(findings).contains(
            Finding("/api/v1/auth/register", "RegisterRequest.phoneNumber"),
            Finding("/api/v1/content/inquiry", "InquiryCreateRequest.email"),
            Finding("/api/v1/member/me", "MemberResponse.email"),
            Finding("/api/v1/admin/users/search", "MemberSearchResponse.memberName"),
            Finding("/api/v1/partner/bookings", "PartnerBooking.memo"),
            Finding("/api/v1/partner/bookings", "PartnerBookingConfirmation.contractTargetName"),
            Finding("/api/v1/stop", "StopController.getBusStop(stopName)"),
        )
    }

    @Test
    fun `검사기는 로그인 아이디와 사업자등록번호를 찾는다`() {
        assertThat(findings).contains(
            Finding("/api/v1/auth/login", "LoginRequest.loginId"),
            Finding("/api/v1/auth/register", "RegisterRequest.businessNumber"),
            Finding("/api/v1/admin/users/search", "MemberSearchResponse.loginId"),
            Finding("/api/v1/admin/users/search", "AdminUserMemberController.searchUserMembers(businessNumber)"),
        )
        assertThat(listOf("memberLoginId", "login_id", "agencyBusinessNumber")).allMatch { isPersonal(it) }
        assertThat(listOf("id", "memberId", "contractNumber")).noneMatch { isPersonal(it) }
    }

    private fun personalFieldsOf(handler: HandlerMethod): Set<String> {
        val function = requireNotNull(handler.method.kotlinFunction) { "${handler.method}" }
        val owner = "${handler.beanType.simpleName}.${function.name}"
        val fields = sortedSetOf<String>()
        val visited = mutableSetOf<KClass<*>>()

        function.valueParameters.filterNot { it.hasAnnotation<CurrentMember>() }.forEach { parameter ->
            parameterNames(parameter).filter(::isPersonal).forEach { fields += "$owner($it)" }
            collect(parameter.type, visited, fields)
        }
        collect(function.returnType, visited, fields)

        return fields
    }

    /** `@RequestParam("name")`처럼 이름을 따로 정한 파라미터는 그 이름도 본다. */
    private fun parameterNames(parameter: KParameter): Set<String> {
        val declared = parameter.annotations.flatMap { annotation ->
            annotation.annotationClass.memberProperties
                .filter { it.name == "value" || it.name == "name" }
                .mapNotNull { it.getter.call(annotation) as? String }
        }

        return (declared + parameter.name.orEmpty()).filter { it.isNotBlank() }.toSet()
    }

    /** 이 저장소 DTO의 공개 속성과 제네릭 인수를 끝까지 따라간다. 계산해서 돌려주는 속성도 응답에 나가므로 함께 본다. */
    private fun collect(
        type: KType,
        visited: MutableSet<KClass<*>>,
        fields: MutableSet<String>,
    ) {
        type.arguments.mapNotNull { it.type }.forEach { collect(it, visited, fields) }
        val dto = type.classifier as? KClass<*> ?: return
        if (!dto.java.name.startsWith(BASE_PACKAGE) || dto.java.isEnum || !visited.add(dto)) return

        dto.memberProperties.filter { it.visibility == KVisibility.PUBLIC }.forEach {
            if (isPersonal(it.name)) fields += "${dto.simpleName}.${it.name}"
            collect(it.returnType, visited, fields)
        }
    }

    /** 여러 낱말로 된 이름은 쪼개면 뜻이 사라지므로 붙인 채로 끝부분을 비교한다. */
    private fun isPersonal(name: String): Boolean {
        val words = name.split(WORD_BOUNDARY).map { it.lowercase() }
        val joined = words.joinToString("")

        return words.any { it in PERSONAL_WORDS || it.endsWith("name") } || PERSONAL_NAMES.any { joined.endsWith(it) }
    }

    private companion object {

        const val BASE_PACKAGE = "com.media.bus."

        val WORD_BOUNDARY = Regex("(?<=[a-z0-9])(?=[A-Z])|[_-]")

        val PERSONAL_WORDS = setOf(
            "names", "phone", "mobile", "tel", "contact", "address", "email", "mail",
            "memo", "note", "notes", "comment", "remark", "reason",
        )

        val PERSONAL_NAMES = setOf("loginid", "businessnumber")

        val STOP_AND_REGION_NAMES = setOf(
            "StopController.getBusStop(stopName)",
            "AdminStopPriceController.getStop(stopName)",
            "BusStopResponse.stopName",
            "StopResponse.stopName",
            "StopMarkerResponse.stopName",
            "ManagedStop.stopName",
            "ManagedStop.regionName",
            "CreateSimpleStopRequest.stopName",
            "AdminRegionResponse.name",
            "MyReservationResponse.stopName",
            "MyReservationDetailResponse.stopName",
        )

        val ROLE_AND_PERMISSION_NAMES = setOf(
            "AdminAuthorizationController.revokePermission(permissionName)",
            "AssignPermissionRequest.permissionName",
            "ChangeMemberRoleRequest.roleName",
            "PermissionResponse.name",
            "PermissionResponse.displayName",
            "RoleResponse.name",
            "RoleResponse.displayName",
            "RoleDetailResponse.name",
            "RoleDetailResponse.displayName",
        )

        val EXCEPTIONS = STOP_AND_REGION_NAMES + ROLE_AND_PERMISSION_NAMES
    }
}
