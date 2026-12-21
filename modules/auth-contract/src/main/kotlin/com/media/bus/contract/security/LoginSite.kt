package com.media.bus.contract.security

import com.media.bus.common.entity.common.BaseEnum
import com.media.bus.contract.entity.member.MemberType

/**
 * ## 로그인한 사이트
 *
 * 같은 브라우저에서 일반 사이트와 관리자 사이트에 따로 로그인할 수 있으므로, 세션마다 어느 사이트의 로그인인지 남긴다.
 * - 관리자와 파트너 계정은 관리자 사이트에서만, 그 밖의 계정은 일반 사이트에서만 로그인한다([accepts]).
 * - `/api/v1/admin` 하위 경로는 관리자 사이트 세션만 받는다.
 *
 * 클라이언트는 [HEADER] 헤더에 [headerValue]를 담아 어느 세션을 쓸지 알린다.
 * 다른 출처의 페이지는 이 헤더를 붙일 수 없으므로(CORS preflight) **CSRF 방어도 겸한다.**
 *
 * @property headerValue [HEADER] 헤더로 주고받는 값
 */
enum class LoginSite(
    override val displayName: String,
    val headerValue: String,
) : BaseEnum {
    USER("일반 사이트", "user"),
    ADMIN("관리자 사이트", "admin"),
    ;

    /** 이 사이트에 로그인할 수 있는 회원 유형인지 확인한다. */
    fun accepts(memberType: MemberType): Boolean = (memberType.isAdmin || memberType.isPartner) == (this == ADMIN)

    companion object {

        const val HEADER = "X-Site"

        fun fromName(name: String): LoginSite? = BaseEnum.fromName<LoginSite>(name)

        /** [HEADER] 헤더 값으로 사이트를 찾는다. 값이 없거나 모르는 값이면 null이다. */
        fun fromHeader(value: String?): LoginSite? = entries.find { it.headerValue == value }
    }
}
