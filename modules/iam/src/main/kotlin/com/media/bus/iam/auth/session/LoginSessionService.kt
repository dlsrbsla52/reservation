package com.media.bus.iam.auth.session

import com.media.bus.contract.security.LoginSite
import com.media.bus.contract.security.MemberPrincipal
import com.media.bus.iam.audit.AuditAction
import com.media.bus.iam.audit.AuditTargetType
import com.media.bus.iam.audit.auditDetail
import com.media.bus.iam.audit.entity.enumerated.AuditActorType
import com.media.bus.iam.audit.service.AuditLogService
import com.media.bus.iam.auth.dto.SessionResponse
import com.media.bus.iam.auth.service.MemberPrincipalService
import com.media.bus.iam.support.ClientIpResolver
import com.media.bus.iam.support.cleanUpAfterCommit
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpSession
import org.slf4j.LoggerFactory
import org.springframework.session.FindByIndexNameSessionRepository
import org.springframework.stereotype.Service
import java.time.Instant
import java.util.*

/** 로그인 세션을 만들고 확인하고 끝내는 서비스 */
@Service
class LoginSessionService(
    private val sessionRepository: FindByIndexNameSessionRepository<*>,
    private val memberPrincipalService: MemberPrincipalService,
    private val auditLogService: AuditLogService,
    private val properties: LoginSessionProperties,
) {

    private val log = LoggerFactory.getLogger(javaClass)

    companion object {

        private const val USER_AGENT_MAX_LENGTH = 500
    }

    /** 로그인한 회원의 세션을 새로 만든다. 이전 세션은 지워 세션 고정 공격을 막는다. */
    fun start(request: HttpServletRequest, principal: MemberPrincipal) {
        request.getSession(false)?.invalidate()

        val now = Instant.now()
        val lifetime = properties.lifetimeOf(principal.site)
        val login = LoginSession(
            principal = principal,
            displayId = UUID.randomUUID().toString(),
            deviceInfo = request.getHeader("User-Agent")?.take(USER_AGENT_MAX_LENGTH),
            ip = ClientIpResolver.resolve(request),
            expiresAt = now + lifetime.maxLifetime,
            checkedAt = Instant.EPOCH,
        )
        val session = request.getSession(true)
        session.maxInactiveInterval = lifetime.idleTimeout.toSeconds().toInt()
        login.toAttributes().forEach(session::setAttribute)

        log.info(
            "[LoginSessionService.start] 로그인 세션 시작. memberId={}, sessionId={}, site={}",
            principal.id,
            login.displayId,
            principal.site,
        )
        auditLogService.success(
            actorId = principal.id,
            actorType = AuditActorType.of(principal.memberType),
            action = AuditAction.LOGIN,
            targetType = AuditTargetType.MEMBER,
            targetId = principal.id.toString(),
            detail = auditDetail("sessionId" to login.displayId, "site" to principal.site.name),
        )
    }

    /** 요청의 세션에서 로그인한 회원을 찾는다. 로그인 상태가 아니면 null이다. */
    fun findMember(request: HttpServletRequest, site: LoginSite): MemberPrincipal? {
        val session = request.getSession(false) ?: return null
        val login = loginOf(session) ?: return unreadable(session)
        if (login.principal.site != site) return null

        val now = Instant.now()

        if (now >= login.expiresAt) {
            session.invalidate()

            return null
        }

        if (now < login.checkedAt + properties.recheckInterval) return login.principal

        val latest = memberPrincipalService.findLoginable(login.principal.id, site)

        if (latest == null || latest.passwordRevision != login.principal.passwordRevision) {
            log.info(
                "[LoginSessionService.findMember] 로그인을 유지할 수 없는 회원의 세션 종료. memberId={}, reason={}",
                login.principal.id,
                if (latest == null) "NOT_LOGINABLE" else "PASSWORD_CHANGED",
            )
            session.invalidate()

            return null
        }

        login.copy(principal = latest, checkedAt = now).memberAttributes().forEach(session::setAttribute)

        return latest
    }

    /** 지금 세션을 로그아웃한다. */
    fun end(request: HttpServletRequest, member: MemberPrincipal) {
        val session = request.getSession(false) ?: return
        val displayId = loginOf(session)?.displayId
        session.invalidate()

        log.info("[LoginSessionService.end] 로그아웃. memberId={}, sessionId={}", member.id, displayId)
        auditLogService.success(
            actorId = member.id,
            actorType = AuditActorType.of(member.memberType),
            action = AuditAction.LOGOUT,
            targetType = AuditTargetType.SESSION,
            targetId = displayId,
        )
    }

    /** 회원의 로그인 세션 목록을 최근에 쓴 순서로 돌려준다. */
    fun list(request: HttpServletRequest, memberId: UUID): List<SessionResponse> {
        val currentId = currentDisplayId(request)

        return sessionsOf(memberId).map { it.toResponse(currentId) }.sortedByDescending { it.lastAccessedAt }
    }

    /** 본인의 세션 하나를 로그아웃한다. 맞는 세션이 없으면 감사 기록을 남기지 않고, 받은 값은 실제 세션 ID일 수 있어 로그에도 남기지 않는다. */
    fun revoke(member: MemberPrincipal, displayId: String) {
        val targets = sessionsOf(member.id).filter { it.login.displayId == displayId }

        if (targets.isEmpty()) {
            log.info("[LoginSessionService.revoke] 로그아웃할 세션 없음. memberId={}, revoked=0", member.id)

            return
        }

        targets.forEach { sessionRepository.deleteById(it.sessionId) }

        log.info("[LoginSessionService.revoke] 세션 로그아웃. memberId={}, sessionId={}, revoked={}", member.id, displayId, targets.size)

        auditLogService.success(
            actorId = member.id,
            actorType = AuditActorType.of(member.memberType),
            action = AuditAction.SESSION_REVOKE,
            targetType = AuditTargetType.SESSION,
            targetId = displayId,
        )
    }

    /** 지금 세션을 뺀 본인의 나머지 세션을 모두 로그아웃한다. 지운 세션이 없으면 감사 기록을 남기지 않는다. */
    fun revokeOthers(request: HttpServletRequest, member: MemberPrincipal) {
        val currentId = currentDisplayId(request)
        val others = sessionsOf(member.id).filter { it.login.displayId != currentId }
        others.forEach { sessionRepository.deleteById(it.sessionId) }

        log.info(
            "[LoginSessionService.revokeOthers] 다른 세션 {}개 로그아웃. memberId={}, sessionId={}",
            others.size,
            member.id,
            currentId,
        )

        if (others.isEmpty()) return

        auditLogService.success(
            actorId = member.id,
            actorType = AuditActorType.of(member.memberType),
            action = AuditAction.SESSION_REVOKE_OTHERS,
            targetType = AuditTargetType.SESSION,
            detail = auditDetail("revokedCount" to others.size, "currentSessionId" to currentId),
        )
    }

    /** 회원의 모든 세션을 끝낸다. 세션 저장소 장애면 실패한다. 로그아웃 자체가 목적인 강제 로그아웃이 쓴다. */
    fun endAll(memberId: UUID) {
        sessionRepository.findByPrincipalName(memberId.toString()).keys.forEach(sessionRepository::deleteById)
    }

    /** 업무를 커밋하고 감사 기록을 남긴 뒤 모든 세션을 끝낸다. 저장소 장애면 ERROR만 남기고, 남은 세션은 로그인 재확인에서 끊긴다. */
    fun endAllAfterCommit(memberId: UUID, reason: String) = cleanUpAfterCommit("$reason 뒤 세션 끝내기", memberId) { endAll(memberId) }

    private fun sessionsOf(memberId: UUID): List<MemberSession> =
        sessionRepository.findByPrincipalName(memberId.toString()).values.mapNotNull { session ->
            LoginSession.from { session.getAttribute<Any>(it) }?.let {
                MemberSession(session.id, it, session.creationTime, session.lastAccessedTime)
            }
        }.filter { Instant.now() < it.login.expiresAt }

    /** 로그인한 회원이 적혀 있는데 읽지 못한 세션이면 흔적을 남긴다. 세션 형식을 바꾼 배포 뒤의 대량 로그아웃을 알아채기 위해서다. */
    private fun unreadable(session: HttpSession): MemberPrincipal? {
        if (session.getAttribute(FindByIndexNameSessionRepository.PRINCIPAL_NAME_INDEX_NAME) != null) {
            log.warn("[LoginSessionService.findMember] 형식이 맞지 않아 읽지 못한 로그인 세션. 로그인하지 않은 것으로 처리한다.")
        }

        return null
    }

    private fun currentDisplayId(request: HttpServletRequest): String? =
        request.getSession(false)?.let(::loginOf)?.displayId

    private fun loginOf(session: HttpSession): LoginSession? = LoginSession.from(session::getAttribute)

    /** 세션 저장소에서 읽은 로그인 세션 */
    private data class MemberSession(
        val sessionId: String,
        val login: LoginSession,
        val createdAt: Instant,
        val lastAccessedAt: Instant,
    ) {

        fun toResponse(currentId: String?): SessionResponse = SessionResponse(
            sessionId = login.displayId,
            deviceInfo = login.deviceInfo,
            ip = login.ip,
            issuedAt = createdAt.toEpochMilli(),
            lastAccessedAt = lastAccessedAt.toEpochMilli(),
            current = login.displayId == currentId,
        )
    }
}
