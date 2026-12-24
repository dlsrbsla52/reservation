package com.media.bus.contract.entity.member

import com.media.bus.common.entity.common.BaseEnum

/**
 * ## 회원의 기능별 권한을 정의하는 Enum
 *
 * 역할별 보유 권한은 DB(auth.role_permission)에서 관리하며,
 * `@Authorize` 어노테이션의 permissions 조건으로 선언적 인가 체크에 활용됩니다.
 * MANAGE는 READ+WRITE+DELETE를 포함하는 최상위 권한으로,
 * MANAGE를 보유한 회원은 모든 Permission 요청을 통과합니다.
 */
@Suppress("unused")
enum class Permission(
    override val displayName: String,
) : BaseEnum {
    READ("조회"),
    WRITE("등록/수정"),
    DELETE("삭제"),
    MANAGE("관리 — READ+WRITE+DELETE 포함"),
    ;

    companion object {

        fun fromName(name: String): Permission? = BaseEnum.fromName<Permission>(name)
    }
}
