package com.media.bus.iam.auth.session

import com.media.bus.common.entity.common.BaseEnum
import com.media.bus.contract.entity.member.MemberType
import com.media.bus.contract.entity.member.Permission
import com.media.bus.contract.security.LoginSite
import com.media.bus.contract.security.MemberPrincipal
import org.springframework.session.FindByIndexNameSessionRepository
import java.time.Instant
import java.util.*

/** 세션에 담는 로그인 정보. 세션 ID는 그 자체가 로그인 자격이므로 밖에는 [displayId]만 내보낸다. */
data class LoginSession(
    val principal: MemberPrincipal,
    val displayId: String,
    val deviceInfo: String?,
    val ip: String?,
    val expiresAt: Instant,
    val checkedAt: Instant,
) {

    /** 세션에 저장할 전체 속성 */
    fun toAttributes(): Map<String, String> = memberAttributes() + listOfNotNull(
        FindByIndexNameSessionRepository.PRINCIPAL_NAME_INDEX_NAME to principal.id.toString(),
        SITE to principal.site.name,
        DISPLAY_ID to displayId,
        deviceInfo?.let { DEVICE_INFO to it },
        ip?.let { IP to it },
        EXPIRES_AT to expiresAt.toEpochMilli().toString(),
    )

    /** DB에서 다시 확인할 때마다 바뀌는 속성 */
    fun memberAttributes(): Map<String, String> = mapOf(
        PASSWORD_REVISION to principal.passwordRevision.toString(),
        MEMBER_TYPE to principal.memberType.name,
        EMAIL_VERIFIED to principal.emailVerified.toString(),
        PASSWORD_CHANGE_REQUIRED to principal.passwordChangeRequired.toString(),
        PERMISSIONS to principal.permissions.joinToString(",") { it.name },
        CHECKED_AT to checkedAt.toEpochMilli().toString(),
    )

    companion object {

        private const val PASSWORD_REVISION = "passwordRevision"
        private const val SITE = "site"
        private const val MEMBER_TYPE = "memberType"
        private const val EMAIL_VERIFIED = "emailVerified"
        private const val PASSWORD_CHANGE_REQUIRED = "passwordChangeRequired"
        private const val PERMISSIONS = "permissions"
        private const val DISPLAY_ID = "displayId"
        private const val DEVICE_INFO = "deviceInfo"
        private const val IP = "ip"
        private const val EXPIRES_AT = "expiresAt"
        private const val CHECKED_AT = "checkedAt"

        /** 세션 속성에서 로그인 정보를 읽는다. 로그인 세션이 아니면 null이다. */
        fun from(attribute: (String) -> Any?): LoginSession? {
            val text = { name: String -> attribute(name) as? String }
            val principal = MemberPrincipal(
                id = text(FindByIndexNameSessionRepository.PRINCIPAL_NAME_INDEX_NAME)?.let(::uuidOrNull) ?: return null,
                memberType = text(MEMBER_TYPE)?.let(MemberType::fromName) ?: return null,
                emailVerified = text(EMAIL_VERIFIED).toBoolean(),
                permissions = text(PERMISSIONS).orEmpty().split(",").mapNotNull { BaseEnum.fromName<Permission>(it) }.toSet(),
                site = text(SITE)?.let(LoginSite::fromName) ?: return null,
                passwordRevision = text(PASSWORD_REVISION)?.let { uuidOrNull(it) ?: return null } ?: UUID(0, 0),
                passwordChangeRequired = text(PASSWORD_CHANGE_REQUIRED).toBoolean(),
            )

            return LoginSession(
                principal = principal,
                displayId = text(DISPLAY_ID) ?: return null,
                deviceInfo = text(DEVICE_INFO),
                ip = text(IP),
                expiresAt = text(EXPIRES_AT)?.let(::instantOrNull) ?: return null,
                checkedAt = text(CHECKED_AT)?.let(::instantOrNull) ?: return null,
            )
        }

        private fun uuidOrNull(value: String): UUID? = try {
            UUID.fromString(value)
        } catch (_: IllegalArgumentException) {
            null
        }

        private fun instantOrNull(value: String): Instant? = value.toLongOrNull()?.let(Instant::ofEpochMilli)
    }
}
