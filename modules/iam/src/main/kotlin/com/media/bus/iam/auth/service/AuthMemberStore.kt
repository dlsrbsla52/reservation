package com.media.bus.iam.auth.service

import com.media.bus.common.exceptions.BusinessException
import com.media.bus.common.exceptions.NoAuthenticationException
import com.media.bus.common.exceptions.NoAuthorizationException
import com.media.bus.common.result.Result
import com.media.bus.common.result.type.CommonResult
import com.media.bus.contract.entity.member.MemberType
import com.media.bus.contract.security.LoginSite
import com.media.bus.contract.security.MemberPrincipal
import com.media.bus.iam.auth.dto.PasswordResetRequest
import com.media.bus.iam.auth.dto.RegisterRequest
import com.media.bus.iam.auth.guard.RegisterRequestValidator
import com.media.bus.iam.auth.repository.RoleRepository
import com.media.bus.iam.auth.result.AuthResult
import com.media.bus.iam.member.entity.MemberEntity
import com.media.bus.iam.member.entity.enumerated.MemberStatus
import com.media.bus.iam.member.entity.enumerated.MemberStatusAction
import com.media.bus.iam.member.repository.MemberRepository
import com.media.bus.iam.support.saveWithRole
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.util.*

/** 비밀번호를 계산하는 동안 DB 연결을 잡지 않도록, 그 앞뒤의 짧은 트랜잭션만 맡는 서비스 */
@Service
class AuthMemberStore(
    private val memberRepository: MemberRepository,
    private val roleRepository: RoleRepository,
    private val registerRequestValidator: RegisterRequestValidator,
    private val roleResolutionService: RoleResolutionService,
    private val memberPrincipalService: MemberPrincipalService,
) {

    @Transactional(readOnly = true)
    fun findCredential(loginId: String): MemberCredential? = memberRepository.findByLoginId(loginId)?.toCredential()

    @Transactional(readOnly = true)
    fun findCredential(memberId: UUID): MemberCredential? = memberRepository.findById(memberId)?.toCredential()

    /** 비밀번호를 재설정할 수 있는 활성 회원을 아이디 또는 이메일로 찾아 재설정 토큰에 담을 내용을 돌려준다. */
    @Transactional(readOnly = true)
    fun findResettable(request: PasswordResetRequest): PasswordResetTicket? {
        val member = request.loginId?.let { memberRepository.findByLoginId(it) }
            ?: request.email?.let { memberRepository.findByEmail(it) }

        return member?.takeIf { it.status == MemberStatus.ACTIVE }?.let { PasswordResetTicket(it.id.value, it.passwordRevision) }
    }

    /** 비밀번호를 확인한 회원이 지금도 로그인할 수 있으면 인증 정보를 돌려준다. */
    @Transactional(readOnly = true)
    fun createPrincipal(credential: MemberCredential, site: LoginSite): MemberPrincipal {
        val member = memberRepository.findById(credential.memberId).requireUnchanged(credential, CommonResult.BAD_CREDENTIAL_FAIL)
        blockedReason(member.status)?.let { throw NoAuthenticationException(it) }

        return principalOf(member, site)
    }

    /** 비밀번호를 확인한 회원이 스스로 비활성화한 상태면 다시 활성화하고 인증 정보를 돌려준다. */
    @Transactional
    fun reactivate(credential: MemberCredential, site: LoginSite): MemberPrincipal {
        val member = memberRepository.findByIdForUpdate(credential.memberId)
            .requireUnchanged(credential, CommonResult.BAD_CREDENTIAL_FAIL)
        MemberStatusAction.REACTIVATE.requireAllowed(member.status)
        val principal = principalOf(member, site)
        member.transition(MemberStatusAction.REACTIVATE, "사용자 본인 재활성화", member)

        return principal
    }

    /** 현재 비밀번호를 확인한 회원의 비밀번호를 바꾸고 인증 버전을 갱신한다. */
    @Transactional
    fun changePassword(credential: MemberCredential, encodedPassword: String) {
        memberRepository.findByIdForUpdate(credential.memberId)
            .requireUnchanged(credential, AuthResult.CURRENT_PASSWORD_MISMATCH)
            .changePassword(encodedPassword)
    }

    /** 재설정 토큰을 만든 뒤 비밀번호가 바뀌지 않은 활성 회원이면 비밀번호를 바꾸고 인증 버전을 갱신한다. */
    @Transactional
    fun resetPassword(ticket: PasswordResetTicket, encodedPassword: String) {
        val member = memberRepository.findByIdForUpdate(ticket.memberId)
            ?.takeIf { it.status == MemberStatus.ACTIVE && it.passwordRevision == ticket.passwordRevision }
            ?: throw BusinessException(AuthResult.PASSWORD_RESET_TOKEN_INVALID)
        member.changePassword(encodedPassword)
    }

    /** 이메일 인증 토큰으로 확인한 회원을 인증된 상태로 바꾼다 */
    @Transactional
    fun verifyEmail(memberId: UUID) {
        val member = memberRepository.findById(memberId) ?: throw NoAuthenticationException(CommonResult.USER_NOT_FOUND_FAIL)
        member.verifyEmail()
    }

    @Transactional(readOnly = true)
    fun validateRegistration(request: RegisterRequest) = registerRequestValidator.validate(request)

    /** 회원을 저장한다. [onSaved]가 실패하면 가입도 취소된다. */
    @Transactional
    fun register(
        request: RegisterRequest,
        encodedPassword: String,
        onSaved: (UUID) -> Unit,
    ): UUID {
        val member = MemberEntity.create(
            loginId = request.loginId,
            encodedPassword = encodedPassword,
            email = request.email,
            phoneNumber = request.phoneNumber,
            businessNumber = request.businessNumber,
            memberName = request.memberName,
        )
        roleRepository.saveWithRole(member, request.memberType)

        onSaved(member.id.value)

        return member.id.value
    }

    /** 비밀번호를 계산하는 사이에 비밀번호가 바뀌었거나 회원이 없어졌으면 거절한다. */
    private fun MemberEntity?.requireUnchanged(credential: MemberCredential, onChanged: Result): MemberEntity =
        this?.takeIf { it.password == credential.passwordHash } ?: throw NoAuthenticationException(onChanged)

    private fun principalOf(member: MemberEntity, site: LoginSite): MemberPrincipal {
        val memberType = roleResolutionService.resolveMemberType(member.id.value)
        validateLoginSite(memberType, site)

        return memberPrincipalService.create(member, memberType, site)
    }

    /** 활성 상태가 아닌 회원을 막는 사유를 돌려준다. 활성 상태면 null이다. */
    private fun blockedReason(status: MemberStatus): CommonResult? = when (status) {
        MemberStatus.INACTIVE -> CommonResult.ACCOUNT_INACTIVE_FAIL
        MemberStatus.SUSPENDED -> CommonResult.ACCOUNT_SUSPENDED_FAIL
        MemberStatus.WITHDRAWN -> CommonResult.ACCOUNT_WITHDRAWN_FAIL
        MemberStatus.ACTIVE -> null
    }

    /** 계정 유형과 로그인한 사이트가 맞는지 확인한다. */
    private fun validateLoginSite(memberType: MemberType, site: LoginSite) {
        if (site.accepts(memberType)) return
        throw when (site) {
            LoginSite.USER -> NoAuthorizationException(AuthResult.ADMIN_SITE_LOGIN_REQUIRED)
            LoginSite.ADMIN -> NoAuthorizationException(AuthResult.ADMIN_ACCOUNT_REQUIRED)
        }
    }

    private fun MemberEntity.toCredential() = MemberCredential(id.value, password)
}
