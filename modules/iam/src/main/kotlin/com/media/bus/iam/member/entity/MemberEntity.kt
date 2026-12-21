package com.media.bus.iam.member.entity

import com.media.bus.common.entity.common.DateBaseEntity
import com.media.bus.common.entity.common.UuidV7
import com.media.bus.iam.member.entity.enumerated.MemberStatus
import org.jetbrains.exposed.v1.core.dao.id.EntityID
import org.jetbrains.exposed.v1.dao.java.UUIDEntityClass
import java.util.*

/** 회원 인증 정보 Exposed DAO 엔티티 */
class MemberEntity(
    id: EntityID<UUID>,
) : DateBaseEntity(id, MemberTable) {

    companion object : UUIDEntityClass<MemberEntity>(MemberTable) {

        /** 일반 회원 생성 팩토리 — 이메일 미인증 상태로 시작 */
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
            this.email = email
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
            this.email = email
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

    fun withdraw() {
        status = MemberStatus.WITHDRAWN
    }

    fun suspend() {
        status = MemberStatus.SUSPENDED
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

    /** 계정 정지 해제 — SUSPENDED → ACTIVE */
    fun unsuspend() {
        status = MemberStatus.ACTIVE
    }

    /** 사용자 본인에 의한 계정 비활성화 — ACTIVE → INACTIVE */
    fun deactivate() {
        status = MemberStatus.INACTIVE
    }

    /** 비활성 계정 재활성화 — INACTIVE → ACTIVE */
    fun reactivate() {
        status = MemberStatus.ACTIVE
    }
}
