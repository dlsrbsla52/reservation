package com.media.bus.iam.member.entity

import com.media.bus.common.entity.common.DateBaseEntity
import com.media.bus.common.entity.common.UuidV7
import com.media.bus.iam.member.entity.enumerated.MemberStatus
import com.media.bus.iam.member.entity.enumerated.MemberStatusAction
import com.media.bus.iam.support.normalizeEmail
import org.jetbrains.exposed.v1.core.dao.id.EntityID
import org.jetbrains.exposed.v1.dao.java.UUIDEntityClass
import java.util.*

/** 회원 인증 정보 Exposed DAO 엔티티 */
class MemberEntity(
    id: EntityID<UUID>,
) : DateBaseEntity(id, MemberTable) {

    companion object : UUIDEntityClass<MemberEntity>(MemberTable) {

        /** 일반 회원 생성 팩토리 — 이메일 미인증 상태로 시작하고, 이메일은 정리한 값으로 저장한다 */
        fun create(
            loginId: String,
            encodedPassword: String,
            email: String,
            phoneNumber: String,
            businessNumber: String?,
            memberName: String,
        ): MemberEntity = new(UuidV7.generate()) {
            this.loginId = loginId
            this.password = encodedPassword
            this.email = normalizeEmail(email)
            this.phoneNumber = phoneNumber
            this.emailVerified = false
            this.status = MemberStatus.ACTIVE
            this.businessNumber = businessNumber
            this.memberName = memberName
        }

        /** 어드민 회원 생성 팩토리 — 관리자가 직접 생성하므로 이메일 인증 완료 상태이고, 첫 로그인 때 비밀번호를 바꿔야 한다 */
        fun createAdmin(
            loginId: String,
            encodedPassword: String,
            email: String,
            phoneNumber: String,
            memberName: String,
        ): MemberEntity = new(UuidV7.generate()) {
            this.loginId = loginId
            this.password = encodedPassword
            this.email = normalizeEmail(email)
            this.phoneNumber = phoneNumber
            this.emailVerified = true
            this.status = MemberStatus.ACTIVE
            this.businessNumber = null
            this.memberName = memberName
            this.passwordChangeRequired = true
        }
    }

    var loginId by MemberTable.loginId
    var password by MemberTable.password
    var email by MemberTable.email
    var phoneNumber by MemberTable.phoneNumber
    var emailVerified by MemberTable.emailVerified
    var status by MemberTable.status
    var businessNumber by MemberTable.businessNumber
    var memberName by MemberTable.memberName
    var passwordRevision by MemberTable.passwordRevision
        private set
    var passwordChangeRequired by MemberTable.passwordChangeRequired

    fun verifyEmail() {
        emailVerified = true
    }

    /** 허용한 상태에서만 상태를 바꾸고 이력을 남긴다. 정지하면 해제한 뒤에도 옛 세션과 재설정 토큰을 쓸 수 없게 인증 버전도 바꾼다. 회원 행을 잠그고 읽은 뒤에 부른다 */
    fun transition(
        action: MemberStatusAction,
        reason: String,
        changedBy: MemberEntity,
    ) {
        action.requireAllowed(status)
        val previousStatus = status
        status = action.to
        if (action == MemberStatusAction.SUSPEND) passwordRevision = UUID.randomUUID()
        MemberStatusHistoryEntity.create(this, previousStatus, action.to, reason, changedBy)
    }

    fun changePhoneNumber(phoneNumber: String) {
        this.phoneNumber = phoneNumber
    }

    /** 비밀번호 변경 — 이미 암호화된 비밀번호를 전달받는다 */
    fun changePassword(encodedPassword: String) {
        password = encodedPassword
        passwordRevision = UUID.randomUUID()
        passwordChangeRequired = false
    }

    /** 관리자가 다시 발급한 비밀번호로 바꾸고, 다음 로그인 때 변경을 강제한다 */
    fun reissuePassword(encodedPassword: String) {
        password = encodedPassword
        passwordRevision = UUID.randomUUID()
        passwordChangeRequired = true
    }
}
