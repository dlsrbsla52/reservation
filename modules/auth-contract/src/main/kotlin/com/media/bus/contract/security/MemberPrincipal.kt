package com.media.bus.contract.security

import com.media.bus.contract.entity.member.MemberCategory
import com.media.bus.contract.entity.member.MemberType
import com.media.bus.contract.entity.member.Permission
import java.util.*

/**
 * ## 인증된 회원 정보
 *
 * 생성 경로: `app`의 인증 필터가 로그인 세션에서 복원한다.
 * 클라이언트가 보낸 `X-User-*` 헤더로는 만들지 않는다(모듈러 모놀리스 전환 후 헤더 신뢰 경로 제거).
 *
 * request attribute key([REQUEST_ATTRIBUTE_KEY])로 HttpServletRequest에 저장되어
 * AuthorizeHandlerInterceptor 및 CurrentMemberArgumentResolver에서 참조됩니다.
 *
 * 설계 의도: HttpServletRequest.setAttribute()는 요청 객체에 직접 저장이므로
 * ThreadLocal 없이 Virtual Thread 안전하게 사용할 수 있습니다.
 *
 * 회원 유형과 권한은 DB(auth.member_role, auth.role_permission)가 단일 source of truth다.
 * 세션에 복사해 두고 짧은 주기(`auth.session.recheck-interval`)로 다시 읽는다.
 * 아이디·이메일 같은 개인정보는 세션 저장소에 남기지 않으려고 담지 않는다. 필요하면 [id]로 DB에서 조회한다.
 */
data class MemberPrincipal(
    val id: UUID,
    val memberType: MemberType,
    val emailVerified: Boolean,
    val permissions: Set<Permission>,
    val site: LoginSite,
    /** 비밀번호를 바꾸기 전까지 다른 기능을 쓸 수 없는지. 최고 관리자가 만들어 준 계정의 첫 로그인이 해당한다. */
    val passwordChangeRequired: Boolean = false,
    val passwordRevision: UUID = UUID(0, 0),
) {

    companion object {

        // ──────────────────────────────────────────────────────────────
        // 예전 gateway가 하위 서비스에 주입하던 신뢰 헤더 이름.
        // 지금은 아무도 읽지 않고, 인증 필터가 위조 방지를 위해 모든 요청에서 **제거하는 목록**으로만 쓴다.
        // ──────────────────────────────────────────────────────────────
        const val HEADER_USER_ID = "X-User-Id"
        const val HEADER_USER_LOGIN_ID = "X-User-Login-Id"
        const val HEADER_USER_EMAIL = "X-User-Email"
        const val HEADER_USER_ROLE = "X-User-Role"
        const val HEADER_EMAIL_VERIFIED = "X-Email-Verified"
        const val HEADER_USER_PERMISSIONS = "X-User-Permissions"

        /** 인증 필터가 모든 요청에서 제거하는 신뢰 헤더 6개. `X-Email-Verified`는 `X-User-` 접두가 아니므로 접두 검사로 대신하지 않는다. */
        val TRUSTED_HEADERS: Set<String> = setOf(
            HEADER_USER_ID,
            HEADER_USER_LOGIN_ID,
            HEADER_USER_EMAIL,
            HEADER_USER_ROLE,
            HEADER_EMAIL_VERIFIED,
            HEADER_USER_PERMISSIONS,
        )

        /** HttpServletRequest attribute 키 — Filter/Interceptor/Resolver가 공유합니다. */
        const val REQUEST_ATTRIBUTE_KEY = "authenticatedMember"
    }

    // ──────────────────────────────────────────────────────────────
    // 편의 위임 메서드
    // ──────────────────────────────────────────────────────────────

    /** ADMIN 카테고리 여부 */
    fun isAdmin(): Boolean = memberType.isAdmin

    /**
     * 해당 Permission 보유 여부.
     * DB에서 조회된 권한 Set을 직접 확인합니다.
     * MANAGE 권한 보유 시 모든 Permission 요청을 통과합니다.
     */
    fun hasPermission(permission: Permission): Boolean {
        if (permissions.contains(Permission.MANAGE)) return true

        return permissions.contains(permission)
    }

    /** 소속 카테고리 반환 */
    fun category(): MemberCategory = memberType.category
}
