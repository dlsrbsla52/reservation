package com.media.bus.iam.partner.facade

import com.media.bus.iam.audit.AuditAction
import com.media.bus.iam.audit.AuditTargetType
import com.media.bus.iam.audit.service.AuditLogService
import com.media.bus.iam.auth.service.PasswordVerifier
import com.media.bus.iam.auth.session.LoginSessionService
import com.media.bus.iam.partner.dto.CreatePartnerAccountRequest
import com.media.bus.iam.partner.dto.PartnerAccount
import com.media.bus.iam.partner.service.PartnerAccountService
import org.slf4j.LoggerFactory
import org.springframework.dao.DataAccessException
import org.springframework.stereotype.Service
import java.util.*

/** 파트너 계정 관리 Facade. 비밀번호 계산과 감사 기록은 트랜잭션 밖에서 한다 */
@Service
class PartnerAccountFacade(
    private val partnerAccountService: PartnerAccountService,
    private val passwordVerifier: PasswordVerifier,
    private val loginSessionService: LoginSessionService,
    private val auditLogService: AuditLogService,
) {

    private val log = LoggerFactory.getLogger(javaClass)

    /** 이메일과 전화번호가 나오므로 조회 조건 없이 건수만 감사 기록한다 */
    fun findAccounts(adminId: UUID, agencyId: UUID): List<PartnerAccount> =
        partnerAccountService.findAccounts(agencyId).also {
            auditLogService.adminAction(
                adminId,
                AuditAction.MEMBER_SEARCH,
                AuditTargetType.MEMBER,
                null,
                "conditions" to emptyList<String>(),
                "count" to it.size,
            )
        }

    /** 비밀번호를 바꿔야 하는 상태로 계정을 만들어 회사에 연결한다 */
    fun create(
        adminId: UUID,
        agencyId: UUID,
        request: CreatePartnerAccountRequest,
    ): PartnerAccount =
        partnerAccountService.create(adminId, agencyId, request, passwordVerifier.encode(request.password)).also {
            auditLogService.adminAction(
                adminId,
                AuditAction.PARTNER_ACCOUNT_CREATE,
                AuditTargetType.MEMBER,
                it.memberId,
                "agencyId" to agencyId.toString(),
            )
        }

    /** 임시 비밀번호로 바꾸고 감사 기록을 남긴 뒤 모든 세션을 끝낸다. 이 회사의 파트너 계정이 아니면 A0051이다 */
    fun reissuePassword(
        adminId: UUID,
        agencyId: UUID,
        memberId: UUID,
        password: String,
    ) {
        partnerAccountService.reissuePassword(agencyId, memberId, passwordVerifier.encode(password))
        auditLogService.adminAction(
            adminId,
            AuditAction.PARTNER_PASSWORD_REISSUE,
            AuditTargetType.MEMBER,
            memberId,
            "agencyId" to agencyId.toString(),
        )
        endSessions(memberId)
    }

    fun suspend(
        adminId: UUID,
        agencyId: UUID,
        memberId: UUID,
        reason: String,
    ) {
        partnerAccountService.suspend(adminId, agencyId, memberId, reason)
        auditLogService.adminAction(adminId, AuditAction.MEMBER_SUSPEND, AuditTargetType.MEMBER, memberId, "reason" to reason)
    }

    fun unsuspend(
        adminId: UUID,
        agencyId: UUID,
        memberId: UUID,
        reason: String,
    ) {
        partnerAccountService.unsuspend(adminId, agencyId, memberId, reason)
        auditLogService.adminAction(adminId, AuditAction.MEMBER_UNSUSPEND, AuditTargetType.MEMBER, memberId, "reason" to reason)
    }

    fun logout(
        adminId: UUID,
        agencyId: UUID,
        memberId: UUID,
    ) {
        partnerAccountService.logout(agencyId, memberId)
        auditLogService.adminAction(adminId, AuditAction.MEMBER_FORCE_LOGOUT, AuditTargetType.MEMBER, memberId)
    }

    /** 세션 저장소 장애로 끝내지 못하면 ERROR만 남긴다. 남은 세션은 로그인 재확인에서 끊긴다 */
    private fun endSessions(memberId: UUID) {
        try {
            loginSessionService.endAll(memberId)
        } catch (e: DataAccessException) {
            log.error("[PartnerAccountFacade] 임시 비밀번호 다시 발급 뒤 세션 끝내기 실패. memberId={}", memberId, e)
        }
    }
}
