package com.media.bus.iam.audit.entity.enumerated

import com.media.bus.common.entity.common.BaseEnum
import com.media.bus.contract.entity.member.MemberType

/** 감사 로그 행위 주체 유형 */
@Suppress("unused")
enum class AuditActorType(
    override val displayName: String,
) : BaseEnum {
    MEMBER("일반 회원"),
    ADMIN("관리자"),
    PARTNER("파트너"),
    SYSTEM("시스템"),
    ANONYMOUS("미인증"),
    ;

    companion object {

        fun fromName(name: String): AuditActorType? = BaseEnum.fromName<AuditActorType>(name)

        /** 회원 유형에 맞는 행위 주체 유형 */
        fun of(memberType: MemberType): AuditActorType = when {
            memberType.isAdmin -> ADMIN
            memberType.isPartner -> PARTNER
            else -> MEMBER
        }
    }
}
